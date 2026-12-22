import { useCallback, useEffect, useRef, useState } from 'react'
import { executeFlow, subscribeToTrace } from '../api/flowApi'
import { CONFIG_PROPERTIES, LIMITS } from '../constants/config'
import { useTokens } from './useTokens'
import { truncateWithNotice } from '../utils/bodyText'


/**
 * Turns a transport failure into a plain-English explanation with a fix.
 * Returns { title, message }.
 */
function describeFlowError(error) {
  if (error?.kind === 'trace-read-forbidden') {
    // Execute passed (admin token / login / remote-access opt-out) but
    // reading the step stream is loopback-only, so the trace started
    // and may still have run — only watching it was refused.
    return {
      title: 'Trace started, but it cannot be watched from here',
      message:
        'For safety, reading a live trace is restricted to the machine ' +
        'that runs the app (loopback). The admin token, logging in and ' +
        'the remote-access opt-out let you start a trace remotely, but ' +
        'they do not open trace reading — so no steps can be shown ' +
        'here. The request itself may already have run; check the ' +
        'result in your app instead of running it again blindly. To ' +
        'watch traces live, open this page on the machine that runs ' +
        'the app (localhost).' +
        (error.message ? ` Server said: ${error.message}` : ''),
    }
  }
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
  if (status === 429) {
    return {
      title: 'Too many traces at once',
      message:
        'Trace starting is rate-limited and this one was turned away ' +
        '(HTTP 429). Wait a little, then run the trace again.' +
        (serverMessage ? ` Server said: ${serverMessage}` : ''),
    }
  }
  if (error?.kind === 'timeout') {
    return {
      title: 'The trace could not be started in time',
      message:
        'The backend did not answer the start request in time, so no ' +
        'trace was started. Check that your app is running and not ' +
        'stuck, then try again.',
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
  const { adminToken, setAdminToken } = useTokens()
  const [steps, setSteps] = useState([])
  // Steps dropped by the retention cap (LIMITS.maxFlowSteps).
  const [stepsDropped, setStepsDropped] = useState(0)
  const stepsReceivedRef = useRef(0)
  const [status, setStatus] = useState('idle') // idle | running | done | error
  const [finalResponse, setFinalResponse] = useState(null)
  const [error, setError] = useState(null)
  const [lastRequest, setLastRequest] = useState(null)
  const [lastTraceId, setLastTraceId] = useState(null)
  // { rejected } when execute answered 403 and no usable admin token is
  // set — the view shows the shared AdminTokenPrompt; submitting retries.
  const [needsAdminToken, setNeedsAdminToken] = useState(null)
  const lastTokenRef = useRef(null)
  const executeAbortRef = useRef(null)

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
    executeAbortRef.current?.abort()
    stopStream()
    setSteps([])
    setStepsDropped(0)
    stepsReceivedRef.current = 0
    setStatus('idle')
    setFinalResponse(null)
    setError(null)
    setLastTraceId(null)
    setNeedsAdminToken(null)
  }, [stopStream])

  /**
   * Stop watching this trace: abort the start request if it is still in
   * flight and close the step stream. This does NOT cancel the backend
   * request, which may still run to completion — the UI says so.
   */
  const stopWatching = useCallback(() => {
    runSeqRef.current += 1
    executeAbortRef.current?.abort()
    stopStream()
    setStatus((previous) => (previous === 'running' ? 'stopped' : previous))
  }, [stopStream])

  const send = useCallback(
    async (request, bearerToken, adminTokenOverride) => {
      lastTokenRef.current = bearerToken ?? null
      setNeedsAdminToken(null)
      const seq = ++runSeqRef.current
      stopStream()
      setLastRequest(request)
      setLastTraceId(null)
      setSteps([])
      setStepsDropped(0)
      stepsReceivedRef.current = 0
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

      const executeController = new AbortController()
      executeAbortRef.current = executeController
      try {
        const { traceId } = await executeFlow(
          request,
          bearerToken,
          adminTokenOverride ?? (adminToken || undefined),
          executeController.signal,
        )
        if (runSeqRef.current !== seq) return
        setLastTraceId(traceId)

        armTimeout()
        cleanupRef.current = subscribeToTrace(
          traceId,
          (step) => {
            if (runSeqRef.current !== seq) return
            armTimeout()
            stepsReceivedRef.current += 1
            setStepsDropped(
              Math.max(0, stepsReceivedRef.current - LIMITS.maxFlowSteps),
            )
            setSteps((prev) => [...prev, step].slice(-LIMITS.maxFlowSteps))
          },
          (done) => {
            if (runSeqRef.current !== seq) return
            stopStream()
            setFinalResponse(
              done && typeof done.responseBody === 'string'
                ? {
                    ...done,
                    responseBody: truncateWithNotice(
                      done.responseBody,
                      LIMITS.maxDisplayedBodyChars,
                    ),
                  }
                : done,
            )
            setStatus('done')
          },
          (streamError) => fail(describeFlowError(streamError)),
        )
      } catch (err) {
        if (runSeqRef.current !== seq || err?.name === 'AbortError') return
        if (err?.status === 403) {
          // Offer the shared admin-token prompt instead of a dead end.
          const hadToken = Boolean(adminTokenOverride ?? adminToken)
          if (hadToken) setAdminToken('')
          stopStream()
          setStatus('idle')
          setNeedsAdminToken({ rejected: hadToken })
          return
        }
        fail(describeFlowError(err))
      }
    },
    [stopStream, clearTimers, adminToken, setAdminToken],
  )

  /** Saves the entered admin token (memory only) and retries the trace. */
  const submitAdminToken = useCallback(
    (token) => {
      const trimmed = token.trim()
      if (!trimmed || !lastRequest) return
      setAdminToken(trimmed)
      send(lastRequest, lastTokenRef.current, trimmed)
    },
    [lastRequest, send, setAdminToken],
  )

  const dismissAdminToken = useCallback(() => setNeedsAdminToken(null), [])

  const retry = useCallback(() => {
    if (lastRequest) send(lastRequest, lastTokenRef.current)
  }, [lastRequest, send])

  return {
    steps, stepsDropped, status, finalResponse, error, lastRequest, lastTraceId,
    send, retry, reset, stopWatching,
    needsAdminToken, submitAdminToken, dismissAdminToken,
  }
}
