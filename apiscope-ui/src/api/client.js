import { extractServerMessage } from '../utils/errors'
import { LIMITS } from '../constants/config'
import { truncationNotice } from '../utils/bodyText'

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
/**
 * Reads a response body up to maxChars characters, then stops and
 * cancels the rest instead of buffering an unbounded body. Returns
 * { text, truncated } — callers decide how to present a cut-off body
 * (Try It shows it with a notice; the JSON client refuses it, since
 * half a JSON document cannot be trusted).
 */
export async function readCappedBody(response, maxChars) {
  if (!response.body?.getReader) {
    const text = await response.text()
    return text.length > maxChars
      ? { text: text.slice(0, maxChars), truncated: true }
      : { text, truncated: false }
  }
  const reader = response.body.getReader()
  const decoder = new TextDecoder()
  let text = ''
  for (;;) {
    const { done, value } = await reader.read()
    if (done) break
    text += decoder.decode(value, { stream: true })
    if (text.length > maxChars) {
      await reader.cancel().catch(() => {})
      return { text: text.slice(0, maxChars), truncated: true }
    }
  }
  text += decoder.decode()
  return text.length > maxChars
    ? { text: text.slice(0, maxChars), truncated: true }
    : { text, truncated: false }
}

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
  let truncated = false
  try {
    response = await fetch(url, { ...rest, headers, signal: controller.signal })
    // Keep the timer (and the caller's abort listener) armed until the
    // body is fully read: headers arriving is not the request finishing.
    ;({ text, truncated } = await readCappedBody(response, LIMITS.maxResponseBodyChars))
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

  if (truncated && response.ok) {
    // Half a JSON document cannot be shown as if it were whole.
    const error = new Error(
      'The response was too large for the browser UI to hold safely. ' +
        truncationNotice(LIMITS.maxResponseBodyChars) +
        ' Narrow the request (filters, paging) or check the application logs.',
    )
    error.status = response.status
    error.kind = 'response-too-large'
    throw error
  }

  if (!response.ok) {
    const serverMessage = extractServerMessage(data)
    const error = new Error(
      (serverMessage ?? `HTTP ${response.status}`) +
        (truncated ? ` ${truncationNotice(LIMITS.maxResponseBodyChars)}` : ''),
    )
    error.status = response.status
    error.data = data
    error.serverMessage = serverMessage
    error.kind = data && typeof data === 'object' ? data.kind ?? null : null
    throw error
  }

  return { data, status: response.status, ok: response.ok }
}
