import { apiClient } from './client'
import { FLOW_EXECUTE_URL, flowTraceUrl } from '../constants/apiUrls'
import { extractServerMessage } from '../utils/errors'
import { bearerHeader } from '../utils/authHeader'
import { ADMIN_TOKEN_HEADER, LIMITS } from '../constants/config'

/**
 * Flow Tracer transport.
 *
 * executeFlow throws an Error carrying .status and .serverMessage (or
 * .kind 'network'/'timeout') so the UI can explain 400/403/etc. in plain
 * English. subscribeToTrace reports problems as { kind, message } where
 * kind is 'server' (the backend sent an error event, e.g. unknown
 * traceId) or 'connection-lost' (the SSE connection dropped).
 */

/**
 * Starts a traced execution. Returns { traceId } immediately — the actual
 * request runs asynchronously and its steps stream over SSE.
 *
 * The bearer token travels twice, deliberately: as the Authorization
 * header (so the host app's security filter can authenticate this
 * execute call itself) and as authorizationHeader in the body (which is
 * what the backend forwards to the target endpoint — the header alone
 * is consumed by the execute call and never forwarded).
 */
export async function executeFlow(request, bearerToken, adminToken, signal) {
  const authorization = bearerHeader(bearerToken)
  const { data } = await apiClient(FLOW_EXECUTE_URL, {
    method: 'POST',
    signal,
    timeoutMs: LIMITS.traceRequestTimeoutMs,
    headers: {
      ...(authorization ? { Authorization: authorization } : {}),
      ...(adminToken ? { [ADMIN_TOKEN_HEADER]: adminToken } : {}),
    },
    body: JSON.stringify({ ...request, authorizationHeader: authorization }),
  })
  if (!data?.traceId) {
    const error = new Error('The backend accepted the trace but returned no trace id.')
    error.data = data
    throw error
  }
  return data
}

/**
 * Subscribes to the step stream for a trace.
 *
 * @returns {() => void} cleanup — closes the EventSource. Closing only
 *   stops watching; the backend request itself may still finish.
 */
export function subscribeToTrace(traceId, onStep, onDone, onError) {
  const source = new EventSource(flowTraceUrl(traceId))
  let finished = false

  const finish = (fn, arg) => {
    if (finished) return
    finished = true
    source.close()
    fn(arg)
  }

  source.addEventListener('step', (event) => {
    try {
      onStep(JSON.parse(event.data))
    } catch {
      // A malformed step should not kill the whole trace; skip it.
    }
  })

  source.addEventListener('done', (event) => {
    let payload = {}
    try {
      payload = JSON.parse(event.data)
    } catch {
      payload = { responseBody: event.data }
    }
    finish(onDone, payload)
  })

  // Both a server-sent `error` event (which has data) and a dropped
  // connection (which does not) land here. Closing immediately also stops
  // EventSource's automatic reconnect, which would replay/duplicate steps.
  source.addEventListener('error', (event) => {
    if (finished) return
    if (event.data) {
      const message = extractServerMessage(event.data) ?? event.data
      finish(onError, { kind: 'server', message })
    } else {
      finish(onError, {
        kind: 'connection-lost',
        message: 'The live trace connection was lost before the trace finished.',
      })
    }
  })

  return () => {
    finished = true
    source.close()
  }
}
