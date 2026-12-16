import { useCallback, useEffect, useRef, useState } from 'react'
import { executeFlow, subscribeToTrace } from '../api/flowApi'
import { CONFIG_PROPERTIES, LIMITS } from '../constants/config'
import { useTokens } from './useTokens'


/**
 * Turns a transport failure into a plain-English explanation with a fix.
 * Returns { title, message }.
 */
function describeFlowError(error) {
  if (error?.kind === 'connection-lost') {
    return {
      title: 'Trace connection lost',
      message:
        'The live connection to the backend dropped before the trace finished, ' +
        'so steps may be missing. Check that your app is still running, then ' +
        'run the trace again.',
    }
  }
  if (error?.kind === 'server') {
    const serverMessage = error.message ?? ''
    const unknownTrace = /not found|unknown|expired|no such/i.test(serverMessage)
    return {
      title: unknownTrace ? 'Trace not found' : 'The trace failed',
      message:
        (serverMessage ? `Server said: ${serverMessage} ` : '') +
        (unknownTrace
          ? 'The trace may have expired or the app restarted. Run the trace again.'
          : 'Fix the cause above, then run the trace again.'),
    }
  }
  if (error?.kind === 'network') {
    return {
      title: "Couldn't reach the backend",
      message:
        'The trace request never reached the APIScope backend. Check that your ' +
        'Spring Boot app is running, then try again.',
    }
  }

  const { status, serverMessage } = error ?? {}
  if (status === 403) {
    return {
      title: 'Flow Tracer execute is protected',
      message:
        'For safety, traces can only be started by a loopback caller, with ' +
        'the admin token, or by a logged-in user. Open this page on the ' +
        'machine that runs the app (localhost), log in, or — only on a ' +
        `trusted network — set ${CONFIG_PROPERTIES.flowAllowRemoteAccess}=true in your ` +
        'application configuration and restart.' +
        (serverMessage ? ` Server said: ${serverMessage}` : ''),
    }
  }
  if (status === 400) {
    return {
      title: 'The trace request was rejected',
      message:
        (serverMessage
          ? `Server said: ${serverMessage} `
          : 'The backend could not accept this request. ') +
        'Check the endpoint, parameters and request body, then try again.',
    }
  }
  if (status === 404) {
    return {
      title: 'Flow Tracer is not available',
      message:
        'The trace endpoint answered 404 (not found). The APIScope flow module ' +
        'may not be on the classpath, or the app is running an older version.' +
        (serverMessage ? ` Server said: ${serverMessage}` : ''),
    }
  }
  return {
    title: 'The trace could not be started',
    message:
      (status ? `The backend answered HTTP ${status}. ` : '') +
      (serverMessage ? `Server said: ${serverMessage} ` : '') +
      'Check the application logs, then try again.',
  }
}

/**
 * Flow Tracer state machine: idle → running → done | error.
 *
 * Every failure lands in `error` as { title, message } for display, the
 * last request is kept for one-click retry, and a trace that goes silent
 * for 30s is reported as timed out instead of spinning forever.
 */
export function useFlowTracer() {
  const { adminToken } = useTokens()
  const [steps, setSteps] = useState([])
  const [status, setStatus] = useState('idle') // idle | running | done | error
  const [finalResponse, setFinalResponse] = useState(null)
  const [error, setError] = useState(null)
  const [lastRequest, setLastRequest] = useState(null)
  const [lastTraceId, setLastTraceId] = useState(null)
  const lastTokenRef = useRef(null)

  const cleanupRef = useRef(null)
  const timeoutRef = useRef(null)
  const runSeqRef = useRef(0)

  const clearTimers = useCallback(() => {
    if (timeoutRef.current) clearTimeout(timeoutRef.current)
    timeoutRef.current = null
  }, [])

  const stopStream = useCallback(() => {
    cleanupRef.current?.()
    cleanupRef.current = null
    clearTimers()
  }, [clearTimers])

  useEffect(
    () => () => {
      runSeqRef.current += 1
      stopStream()
    },
    [stopStream],
  )

  const reset = useCallback(() => {
    runSeqRef.current += 1
    stopStream()
    setSteps([])
    setStatus('idle')
    setFinalResponse(null)
    setError(null)
    setLastTraceId(null)
  }, [stopStream])

  const send = useCallback(
    async (request, bearerToken) => {
      lastTokenRef.current = bearerToken ?? null
      const seq = ++runSeqRef.current
      stopStream()
      setLastRequest(request)
      setLastTraceId(null)
      setSteps([])
      setFinalResponse(null)
      setError(null)
      setStatus('running')

      const fail = (described) => {
        if (runSeqRef.current !== seq) return
        stopStream()
        setError(described)
        setStatus('error')
      }

      const armTimeout = () => {
        clearTimers()
        timeoutRef.current = setTimeout(() => {
          fail({
            title: 'Trace timed out',
            message:
              `No trace updates arrived for ${LIMITS.flowInactivityTimeoutMs / 1000} seconds, so this trace was ` +
              'abandoned. The endpoint may be hanging, or the app may have ' +
              'stopped. Check the app, then run the trace again.',
          })
        }, LIMITS.flowInactivityTimeoutMs)
      }

      try {
        const { traceId } = await executeFlow(request, bearerToken, adminToken || undefined)
        if (runSeqRef.current !== seq) return
        setLastTraceId(traceId)

        armTimeout()
        cleanupRef.current = subscribeToTrace(
          traceId,
          (step) => {
            if (runSeqRef.current !== seq) return
            armTimeout()
            setSteps((prev) => [...prev, step])
          },
          (done) => {
            if (runSeqRef.current !== seq) return
            stopStream()
            setFinalResponse(done)
            setStatus('done')
          },
          (streamError) => fail(describeFlowError(streamError)),
        )
      } catch (err) {
        fail(describeFlowError(err))
      }
    },
    [stopStream, clearTimers, adminToken],
  )

  const retry = useCallback(() => {
    if (lastRequest) send(lastRequest, lastTokenRef.current)
  }, [lastRequest, send])

  return { steps, status, finalResponse, error, lastRequest, lastTraceId, send, retry, reset }
}
