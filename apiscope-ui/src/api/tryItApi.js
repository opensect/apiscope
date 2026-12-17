import { withAppBase } from '../constants/apiUrls'
import { LIMITS } from '../constants/config'
import { bearerHeader } from '../utils/authHeader'
import { fillPath } from '../utils/pathParams'

/** HTTP methods that may carry a request body. */
export const BODY_METHODS = new Set(['POST', 'PUT', 'PATCH'])

/** Exact URL Try It will call (encoded, context-prefixed) for preview. */
export function tryItUrl(path, pathParams, queryParams) {
  let url = withAppBase(fillPath(path, pathParams))
  const filledQuery = Object.entries(queryParams ?? {}).filter(
    ([, v]) => v !== '' && v != null,
  )
  if (filledQuery.length > 0) {
    url = `${url}?${new URLSearchParams(filledQuery).toString()}`
  }
  return url
}

/**
 * Executes a live HTTP request against one of the host app's own endpoints
 * (the "Try it out" panel). This is a real request: POST/PUT/PATCH/DELETE
 * can change data in the host app. Callers must block sending while
 * required parameters are blank (see missingRequired).
 *
 * Never throws: network failures/timeouts come back as
 * { status: 0, ok: false } with a plain-English body.
 */
export async function executeTryIt({ path, httpMethod, pathParams, queryParams, body, token }) {
  const url = tryItUrl(path, pathParams, queryParams)
  const headers = { 'Content-Type': 'application/json' }
  const authorization = bearerHeader(token)
  if (authorization) headers.Authorization = authorization

  try {
    const response = await fetch(url, {
      method: httpMethod,
      headers,
      body: BODY_METHODS.has(httpMethod) && body.trim() ? body : undefined,
      signal: AbortSignal.timeout(LIMITS.tryItTimeoutMs),
    })
    const text = await response.text()
    let pretty = text
    try {
      pretty = JSON.stringify(JSON.parse(text), null, 2)
    } catch {
      // Not JSON — show the body exactly as sent.
    }
    return { status: response.status, ok: response.ok, body: pretty }
  } catch (err) {
    return {
      status: 0,
      ok: false,
      body:
        err?.name === 'TimeoutError'
          ? `No response within ${Math.round(LIMITS.tryItTimeoutMs / 1000)} seconds, so ` +
            'the request was given up on. The endpoint may be hanging or doing ' +
            'very slow work — check the application logs, then retry.'
          : 'No response was received. The app may have stopped, or the request was ' +
            'blocked before it arrived. Check that your Spring Boot app is running, then retry.',
    }
  }
}
