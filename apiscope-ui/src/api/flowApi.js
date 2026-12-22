import { apiClient } from './client'
import { createSseParser } from './sse'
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
 * traceId), 'trace-read-forbidden' (403: trace reads are loopback-only)
 * or 'connection-lost' (the SSE connection dropped).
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
 * Deliberately fetch() + the shared SSE parser instead of EventSource:
 * EventSource hides the HTTP status, so a loopback-only trace read
 * refused with 403 (remote caller who started the trace with the
 * admin token — execute allows that, reading the stream does not)
 * looked exactly like a dropped connection. Fetch exposes the status,
 * reported as { kind: 'trace-read-forbidden', status: 403 } so the
 * view can explain the real reason. Other failures keep the existing
 * kinds: 'server' (backend error event) and 'connection-lost'.
 *
 * @returns {() => void} cleanup — aborts the stream. Closing only
 *   stops watching; the backend request itself may still finish.
 */
export function subscribeToTrace(traceId, onStep, onDone, onError) {
  const controller = new AbortController()
  let finished = false

  const finish = (fn, arg) => {
    if (finished) return
    finished = true
    controller.abort()
    fn(arg)
  }
  const connectionLost = () =>
    finish(onError, {
      kind: 'connection-lost',
      message: 'The live trace connection was lost before the trace finished.',
    })

  fetch(flowTraceUrl(traceId), {
    headers: { Accept: 'text/event-stream' },
    signal: controller.signal,
  })
    .then(async (response) => {
      if (!response.ok) {
        const bodyText = await response.text().catch(() => '')
        const serverMessage = extractServerMessage(bodyText)
        if (response.status === 403) {
          finish(onError, {
            kind: 'trace-read-forbidden',
            status: 403,
            message: serverMessage,
          })
        } else {
          finish(onError, {
            kind: 'server',
            status: response.status,
            message:
              serverMessage ??
              `The trace stream answered HTTP ${response.status}.`,
          })
        }
        return
      }
      if (!response.body) {
        connectionLost()
        return
      }
      const parser = createSseParser((eventName, data) => {
        if (eventName === 'step') {
          try {
            onStep(JSON.parse(data))
          } catch {
            // A malformed step should not kill the whole trace; skip it.
          }
        } else if (eventName === 'done') {
          let payload = {}
          try {
            payload = JSON.parse(data)
          } catch {
            payload = { responseBody: data }
          }
          finish(onDone, payload)
        } else if (eventName === 'error') {
          const message = extractServerMessage(data) ?? data
          finish(onError, { kind: 'server', message })
        }
      })
      const reader = response.body.getReader()
      const decoder = new TextDecoder()
      for (;;) {
        const { done, value } = await reader.read()
        if (done) break
        parser.push(decoder.decode(value, { stream: true }))
        if (finished) {
          await reader.cancel().catch(() => {})
          return
        }
      }
      parser.push(decoder.decode())
      parser.flush()
      // Stream ended without a done/error event.
      if (!finished) connectionLost()
    })
    .catch((err) => {
      if (finished || err?.name === 'AbortError') return
      connectionLost()
    })

  return () => {
    finished = true
    controller.abort()
  }
}
