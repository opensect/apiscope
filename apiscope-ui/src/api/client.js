import { extractServerMessage } from '../utils/errors'

/**
 * Thin fetch wrapper used by the JSON API modules.
 *
 * On failure it throws an Error carrying:
 *   - err.status  HTTP status code (absent for network failures)
 *   - err.data    parsed response body (object or text)
 *   - err.kind    'network' when no response arrived at all
 * so callers can show a plain-English explanation instead of "HTTP 500".
 *
 * @param {string} url
 * @param {RequestInit} [options]
 * @returns {Promise<{ data: any, status: number, ok: boolean }>}
 */
export async function apiClient(url, options = {}) {
  const headers = { ...(options.body ? { 'Content-Type': 'application/json' } : {}), ...options.headers }

  let response
  try {
    response = await fetch(url, { ...options, headers })
  } catch (err) {
    if (err?.name === 'AbortError') throw err
    const error = new Error('Network error — the backend could not be reached.')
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
    error.data = data
    throw error
  }

  return { data, status: response.status, ok: response.ok }
}
