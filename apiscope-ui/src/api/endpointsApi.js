import { apiClient } from './client'
import { ENDPOINTS_URL } from '../constants/apiUrls'

/**
 * Fetches the REST endpoints the backend scanned from the host app.
 * Throws (with .status / .kind === 'network') on failure — callers show
 * the error with a Retry button instead of an empty list.
 *
 * @returns {Promise<Array<object>>}
 */
export async function fetchEndpoints() {
  const { data } = await apiClient(ENDPOINTS_URL)
  if (!Array.isArray(data)) {
    const error = new Error('The endpoints endpoint returned an unexpected response.')
    error.data = data
    throw error
  }
  return data
}
