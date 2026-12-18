import { apiClient } from './client'
import { TESTING_EXECUTE_URL, TESTING_MOCK_DATA_URL } from '../constants/apiUrls'
import { ADMIN_TOKEN_HEADER, LIMITS } from '../constants/config'

/**
 * API Testing transport. Both calls throw an Error carrying .status,
 * .serverMessage and .kind (backend kind, or 'network' / 'timeout'),
 * so the UI can explain every failure in plain English.
 */
function postJson(url, payload, adminToken, timeoutMs) {
  return apiClient(url, {
    method: 'POST',
    timeoutMs,
    headers: adminToken ? { [ADMIN_TOKEN_HEADER]: adminToken } : {},
    body: JSON.stringify(payload),
  }).then(({ data }) => data)
}

/**
 * Sends one real request to a scanned endpoint, via the backend.
 * A target 4xx/5xx still resolves — `status` carries the target's code.
 * Rejects only when the test itself could not run (400/403/429/502/...).
 */
export function executeTestRequest(request, adminToken) {
  return postJson(
    TESTING_EXECUTE_URL,
    request,
    adminToken,
    LIMITS.testingExecuteTimeoutMs,
  )
}

/**
 * Asks the backend to generate realistic mock values for an endpoint's
 * inputs. The LLM is the only generator — there is no fallback: no LLM
 * service down/disabled rejects with 503 / kind
 * 'ai-service-unavailable', an LLM failure or unusable reply with 502 /
 * kind 'llm-error' or 'llm-invalid' (proxied from the AI service).
 * Generating mock data never sends the request — the user reviews, edits,
 * then clicks Send. Every call is a fresh backend call (no caching), so
 * Regenerate really asks the LLM again.
 */
export function generateMockData(endpoint, adminToken) {
  return postJson(
    TESTING_MOCK_DATA_URL,
    endpoint,
    adminToken,
    LIMITS.mockDataTimeoutMs,
  )
}
