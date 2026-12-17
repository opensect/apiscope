import { apiClient } from './client'
import { distributedTraceUrl } from '../constants/apiUrls'
import { LIMITS } from '../constants/config'

/**
 * Fetches one distributed trace by ID.
 * Throws an Error with .status (404 unknown trace, 403 loopback-only)
 * or .kind 'network' / 'timeout'.
 */
export async function fetchTrace(traceId, signal) {
  const { data, status } = await apiClient(distributedTraceUrl(traceId), {
    signal,
    timeoutMs: LIMITS.traceRequestTimeoutMs,
    headers: { Accept: 'application/json' },
  })
  if (!data || typeof data !== 'object') {
    const error = new Error('The trace endpoint returned an unexpected response.')
    error.status = status
    error.data = data
    throw error
  }
  return data
}
