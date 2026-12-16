import { TESTING_EXECUTE_URL, TESTING_MOCK_DATA_URL } from '../constants/apiUrls'
import { extractServerMessage } from '../utils/errors'
import { ADMIN_TOKEN_HEADER } from '../constants/config'

/**
 * API Testing transport. Both calls throw an Error carrying .status,
 * .serverMessage and .kind (when the backend sends one), or
 * .kind === 'network', so the UI
 * can explain every failure in plain English.
 */
async function postJson(url, payload, adminToken) {
  let response
  try {
    response = await fetch(url, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        ...(adminToken ? { [ADMIN_TOKEN_HEADER]: adminToken } : {}),
      },
      body: JSON.stringify(payload),
    })
  } catch (err) {
    const error = new Error('The request could not reach the APIScope backend.')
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
    error.kind = typeof data === 'object' ? data?.kind ?? null : null
    error.data = data
    throw error
  }
  return data
}

/**
 * Sends one real request to a scanned endpoint, via the backend.
 * A target 4xx/5xx still resolves — `status` carries the target's code.
 * Rejects only when the test itself could not run (400/403/502/network).
 *
 * @param {{ httpMethod: string, path: string, pathParams: object,
 *           queryParams: object, headers: object, body: string|null }} request
 * @returns {Promise<{ status: number, durationMs: number, headers: object,
 *                     body: string, truncated: boolean }>}
 */
export function executeTestRequest(request, adminToken) {
  return postJson(TESTING_EXECUTE_URL, request, adminToken)
}

/**
 * Asks the backend to generate realistic mock values for an endpoint's
 * inputs. The LLM is the only generator — there is no fallback: no LLM
 * configured rejects with 503 / kind 'llm-not-configured', an LLM failure
 * or unusable reply with 502 / kind 'llm-error' or 'llm-invalid'.
 * Generating mock data never sends the request — the user reviews, edits,
 * then clicks Send. Every call is a fresh backend call (no caching), so
 * Regenerate really asks the LLM again.
 *
 * @param {{ httpMethod: string, path: string, serviceName?: string }} endpoint
 * @returns {Promise<{ source: 'llm', provider: string|null,
 *                     message: string,
 *                     values: { pathParams: object, queryParams: object,
 *                               headers: object, body: any } }>}
 */
export function generateMockData(endpoint, adminToken) {
  return postJson(TESTING_MOCK_DATA_URL, endpoint, adminToken)
}
