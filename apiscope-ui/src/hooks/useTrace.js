import { useCallback, useRef, useState } from 'react'
import { fetchTrace } from '../api/traces'
import { CONFIG_PROPERTIES } from '../constants/config'

/** Plain-English explanation for a failed trace load. */
function describeTraceError(err, traceId) {
  if (err?.kind === 'network') {
    return {
      title: 'Backend unreachable',
      message:
        'The trace request could not reach your app. Make sure it is ' +
        'running, then try again.',
    }
  }
  if (err?.status === 404) {
    return {
      title: 'Trace not found',
      message:
        `No trace with ID "${traceId}" is known to this app. Check the ID ` +
        'for typos — traces are kept in memory, so an older trace may ' +
        'already have expired or been lost when the app restarted. ' +
        (err.serverMessage ? `Server said: ${err.serverMessage}` : ''),
    }
  }
  if (err?.status === 403) {
    return {
      title: 'Trace view is loopback-only',
      message:
        'For safety, traces can only be viewed from the same machine the ' +
        'app runs on (localhost). To allow remote access, set ' +
        `${CONFIG_PROPERTIES.flowAllowRemoteAccess}=true in your ` +
        'application configuration and restart — only do that on a ' +
        'trusted network.',
    }
  }
  return {
    title: 'Could not load the trace',
    message:
      (err?.serverMessage ?? err?.message ?? 'Something went wrong.') +
      (err?.status ? ` (HTTP ${err.status})` : ''),
  }
}

/**
 * Distributed-trace loading state: idle → loading → done | error.
 * A failed load keeps the searched ID so Retry re-runs the same lookup.
 */
export function useTrace() {
  const [phase, setPhase] = useState('idle')
  const [trace, setTrace] = useState(null)
  const [error, setError] = useState(null)
  const [searchedId, setSearchedId] = useState('')
  const seqRef = useRef(0)

  const load = useCallback(async (rawTraceId) => {
    const traceId = (rawTraceId ?? '').trim()
    if (!traceId) return
    const seq = ++seqRef.current
    setSearchedId(traceId)
    setPhase('loading')
    setError(null)
    try {
      const result = await fetchTrace(traceId)
      if (seqRef.current !== seq) return
      setTrace(result)
      setPhase('done')
    } catch (err) {
      if (seqRef.current !== seq) return
      setTrace(null)
      setError(describeTraceError(err, traceId))
      setPhase('error')
    }
  }, [])

  const retry = useCallback(() => {
    if (searchedId) load(searchedId)
  }, [searchedId, load])

  return { phase, trace, error, searchedId, load, retry }
}
