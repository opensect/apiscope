import { FLOW_EXECUTE_URL, flowTraceUrl } from '../constants/apiUrls'
import { extractServerMessage } from '../utils/errors'
import { ADMIN_TOKEN_HEADER } from '../constants/config'

/**
 * Flow Tracer transport.
 *
 * executeFlow throws an Error carrying .status and .serverMessage (or
 * .kind === 'network') so the UI can explain 400/403/etc. in plain English.
 * subscribeToTrace reports problems as { kind, message } where kind is
 * 'server' (the backend sent an error event, e.g. unknown traceId) or
 * 'connection-lost' (the SSE connection dropped).
 */

function bearerHeader(bearerToken) {
  const token = bearerToken?.trim()
  if (!token) return null
  return token.startsWith('Bearer ') ? token : `Bearer ${token}`
}

/**
 * Starts a traced execution. Returns { traceId } immediately — the actual
 * request runs asynchronously and its steps stream over SSE.
 *
 * @param {{ httpMethod: string, path: string, pathParams: object,
 *           queryParams: object, body: string|null }} request
 */
export async function executeFlow(request, bearerToken, adminToken) {
  const authorization = bearerHeader(bearerToken)
  let response
  try {
    response = await fetch(FLOW_EXECUTE_URL, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        ...(authorization ? { Authorization: authorization } : {}),
        ...(adminToken ? { [ADMIN_TOKEN_HEADER]: adminToken } : {}),
      },
      body: JSON.stringify({ ...request, authorizationHeader: authorization }),
    })
  } catch (err) {
    const error = new Error('The trace request could not reach the backend.')
    error.kind = 'network'
    error.cause = err
    throw error
  }

  const text = await response.text()
  let data = null
  if (text) {
    try {
      data = JSON.parse(text)
    } catch {
      data = text
    }
  }

  if (!response.ok) {
    const serverMessage = extractServerMessage(data)
    const error = new Error(serverMessage ?? `HTTP ${response.status}`)
    error.status = response.status
    error.serverMessage = serverMessage
    error.data = data
    throw error
  }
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
 * @param {string} traceId
 * @param {(step: object) => void} onStep
 * @param {(done: object) => void} onDone
 * @param {(error: { kind: 'server'|'connection-lost', message: string }) => void} onError
 * @returns {() => void} cleanup — closes the EventSource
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
