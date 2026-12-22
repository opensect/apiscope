import { extractServerMessage } from '../utils/errors'

/**
 * Thin fetch wrapper used by the JSON API modules.
 *
 * On failure it throws an Error carrying:
 *   - err.status        HTTP status code (absent for network failures)
 *   - err.data          parsed response body (object or text)
 *   - err.serverMessage plain-English message from the body, if any
 *   - err.kind          'network' | 'timeout' | backend kind (e.g.
 *                       'ai-service-unavailable' from a { error, kind } body)
 * so callers can show a plain-English explanation instead of "HTTP 500".
 *
 * options.timeoutMs aborts the request after that long (kind 'timeout');
 * the deadline covers reading the response body too, not just waiting
 * for the headers — a body that stalls mid-stream still times out.
 * options.signal (caller cancellation) still aborts as AbortError.
 */
export async function apiClient(url, options = {}) {
  const { timeoutMs, signal: callerSignal, ...rest } = options
  const headers = { ...(rest.body ? { 'Content-Type': 'application/json' } : {}), ...rest.headers }

  const controller = new AbortController()
  let timedOut = false
  const timer = timeoutMs
    ? setTimeout(() => {
        timedOut = true
        controller.abort()
      }, timeoutMs)
    : null
  const onCallerAbort = () => controller.abort()
  if (callerSignal) {
    if (callerSignal.aborted) controller.abort()
    else callerSignal.addEventListener('abort', onCallerAbort, { once: true })
  }

  let response
  let text
  try {
    response = await fetch(url, { ...rest, headers, signal: controller.signal })
    // Keep the timer (and the caller's abort listener) armed until the
    // body is fully read: headers arriving is not the request finishing.
    text = await response.text()
  } catch (err) {
    if (timedOut) {
      const error = new Error(
        `The request timed out after ${Math.round(timeoutMs / 1000)} seconds with no answer.`,
      )
      error.kind = 'timeout'
      error.cause = err
      throw error
    }
    if (err?.name === 'AbortError') throw err
    const error = new Error('Network error — the backend could not be reached.')
    error.kind = 'network'
    error.cause = err
    throw error
  } finally {
    if (timer) clearTimeout(timer)
    callerSignal?.removeEventListener('abort', onCallerAbort)
  }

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
    error.data = data
    error.serverMessage = serverMessage
    error.kind = data && typeof data === 'object' ? data.kind ?? null : null
    throw error
  }

  return { data, status: response.status, ok: response.ok }
}
