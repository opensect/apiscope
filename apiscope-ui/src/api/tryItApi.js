/** HTTP methods that may carry a request body. */
export const BODY_METHODS = new Set(['POST', 'PUT', 'PATCH'])

/**
 * Executes a live HTTP request against one of the host app's own endpoints
 * (the "Try it out" panel). This is a real request: POST/PUT/PATCH/DELETE
 * can change data in the host app.
 *
 * Never throws: network failures come back as { status: 0, ok: false }
 * with a plain-English body the panel can display.
 *
 * @param {{
 *   path: string, httpMethod: string,
 *   pathParams: Record<string, string>,
 *   queryParams: Record<string, string>,
 *   body: string, token: string,
 * }} params
 * @returns {Promise<{ status: number, ok: boolean, body: string }>}
 */
export async function executeTryIt({ path, httpMethod, pathParams, queryParams, body, token }) {
  let url = Object.entries(pathParams).reduce(
    (acc, [key, value]) => acc.replace(`{${key}}`, encodeURIComponent(value || key)),
    path,
  )

  const filledQuery = Object.entries(queryParams ?? {}).filter(([, v]) => v !== '' && v != null)
  if (filledQuery.length > 0) {
    url = `${url}?${new URLSearchParams(filledQuery).toString()}`
  }

  const headers = { 'Content-Type': 'application/json' }
  const trimmedToken = token?.trim()
  if (trimmedToken) {
    headers.Authorization = trimmedToken.startsWith('Bearer ')
      ? trimmedToken
      : `Bearer ${trimmedToken}`
  }

  try {
    const response = await fetch(url, {
      method: httpMethod,
      headers,
      body: BODY_METHODS.has(httpMethod) && body.trim() ? body : undefined,
    })
    const text = await response.text()
    let pretty = text
    try {
      pretty = JSON.stringify(JSON.parse(text), null, 2)
    } catch {
      // Not JSON — show the body exactly as sent.
    }
    return { status: response.status, ok: response.ok, body: pretty }
  } catch {
    return {
      status: 0,
      ok: false,
      body:
        'No response was received. The app may have stopped, or the request was ' +
        'blocked before it arrived. Check that your Spring Boot app is running, then retry.',
    }
  }
}
