import { distributedTraceUrl } from '../constants/apiUrls'
import { extractServerMessage } from '../utils/errors'

/**
 * Fetches one distributed trace by ID.
 * Throws an Error with .status (HTTP failures: 404 unknown trace, 403
 * loopback guard) or .kind === 'network'.
 */
export async function fetchTrace(traceId) {
  let response
  try {
    response = await fetch(distributedTraceUrl(traceId), {
      headers: { Accept: 'application/json' },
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
    const error = new Error(
      extractServerMessage(data) ?? `HTTP ${response.status}`,
    )
    error.status = response.status
    error.serverMessage = extractServerMessage(data)
    error.data = data
    throw error
  }
  if (!data || typeof data !== 'object') {
    const error = new Error('The trace endpoint returned an unexpected response.')
    error.status = response.status
    error.data = data
    throw error
  }
  return data
}
