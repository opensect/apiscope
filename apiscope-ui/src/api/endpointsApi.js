import { apiClient } from './client'
import { ENDPOINTS_URL } from '../constants/apiUrls'
import { LIMITS } from '../constants/config'

/**
 * Fetches the REST endpoints the backend scanned from the host app.
 * Throws (with .status / .kind) on failure — callers show the error
 * with a Retry button instead of an empty list.
 */
export async function fetchEndpoints(signal) {
  const { data } = await apiClient(ENDPOINTS_URL, {
    signal,
    timeoutMs: LIMITS.endpointsRequestTimeoutMs,
  })
  if (!Array.isArray(data)) {
    const error = new Error('The endpoints endpoint returned an unexpected response.')
    error.data = data
    throw error
  }
  return data
}
