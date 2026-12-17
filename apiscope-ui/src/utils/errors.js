/**
 * Plain-English error helpers shared by every view, so a failure reads the
 * same way in AI Chat, API Explorer and Flow Tracer.
 */

/**
 * Pulls a human-readable message out of whatever the backend sent back:
 * a JSON body ({ error } / { message } / { detail }), a JSON string, or a
 * short plain-text body. Returns null when there is nothing useful
 * (empty body, an HTML error page, a huge stack trace, ...).
 */
export function extractServerMessage(data) {
  if (data == null) return null

  if (typeof data === 'object') {
    for (const key of ['error', 'message', 'detail', 'title']) {
      const value = data[key]
      if (typeof value === 'string' && value.trim()) return value.trim()
    }
    return null
  }

  if (typeof data === 'string') {
    const text = data.trim()
    if (!text) return null
    if (text.startsWith('{') || text.startsWith('[')) {
      try {
        return extractServerMessage(JSON.parse(text))
      } catch {
        return null
      }
    }
    // Skip HTML error pages and very long bodies — they are not messages.
    if (text.startsWith('<') || text.length > 400) return null
    return text
  }

  return null
}

/** True when a fetch failed before any HTTP response arrived. */
export function isNetworkError(err) {
  return err?.kind === 'network' || err instanceof TypeError
}

/**
 * Describes a failed request in plain English.
 *
 * @param {Error & {status?: number, data?: any, kind?: string}} err
 * @param {string} what  What was being attempted, e.g. "load the endpoint list"
 * @returns {{ title: string, message: string }}
 */
export function describeRequestError(err, what) {
  if (err?.kind === 'timeout') {
    return {
      title: `Couldn't ${what}`,
      message:
        'The backend did not answer in time, so the request was given up ' +
        'on. It may be busy or stuck — check the application logs, then ' +
        'try again.',
    }
  }
  if (isNetworkError(err)) {
    return {
      title: `Couldn't ${what}`,
      message:
        'The APIScope backend could not be reached. Check that your Spring Boot ' +
        'app is still running, then try again.',
    }
  }

  const status = err?.status
  const serverMessage = extractServerMessage(err?.data) ?? extractServerMessage(err?.message)

  if (status === 404) {
    return {
      title: `Couldn't ${what}`,
      message:
        'The backend answered 404 (not found). This part of APIScope may not be ' +
        'enabled in your app, or the app is running an older APIScope version.' +
        (serverMessage ? ` Server said: ${serverMessage}` : ''),
    }
  }
  if (status === 429) {
    return {
      title: `Couldn't ${what}`,
      message:
        'Too many requests in a short time, so this one was turned away ' +
        '(HTTP 429 — rate limited). Wait a little, then try again.' +
        (serverMessage ? ` Server said: ${serverMessage}` : ''),
    }
  }
  if (status === 401 || status === 403) {
    return {
      title: `Couldn't ${what}`,
      message:
        `The backend refused the request (${status} — not allowed). ` +
        (serverMessage ?? 'Check your security configuration.'),
    }
  }
  if (status >= 500) {
    return {
      title: `Couldn't ${what}`,
      message:
        `The backend failed while handling the request (HTTP ${status}). ` +
        (serverMessage
          ? `Server said: ${serverMessage} `
          : '') +
        'Check the application logs for the cause, then try again.',
    }
  }
  return {
    title: `Couldn't ${what}`,
    message:
      (status ? `The backend answered HTTP ${status}. ` : '') +
      (serverMessage ?? 'Please try again.'),
  }
}

const HTTP_STATUS_TEXT = {
  200: 'OK', 201: 'Created', 202: 'Accepted', 204: 'No Content',
  301: 'Moved Permanently', 302: 'Found', 304: 'Not Modified',
  400: 'Bad Request', 401: 'Unauthorized', 403: 'Forbidden',
  404: 'Not Found', 405: 'Method Not Allowed', 409: 'Conflict',
  422: 'Unprocessable Entity', 429: 'Too Many Requests',
  500: 'Internal Server Error', 502: 'Bad Gateway',
  503: 'Service Unavailable', 504: 'Gateway Timeout',
}

/** "200 OK", "404 Not Found", ... (falls back to just the number). */
export function httpStatusLabel(status) {
  if (!status) return 'No response'
  const text = HTTP_STATUS_TEXT[status]
  return text ? `${status} ${text}` : `HTTP ${status}`
}

/** Formats an ISO timestamp for display, or returns null if unusable. */
export function formatTimestamp(iso) {
  if (!iso) return null
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) return null
  return date.toLocaleString([], {
    day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit',
  })
}
