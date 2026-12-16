import { CONFIG_PROPERTIES } from '../../constants/config'
import { describeRequestError, extractServerMessage, isNetworkError } from '../../utils/errors'

/**
 * Plain-English explanation for a failed graph request.
 *
 * The two failures users actually hit get specific guidance:
 *  - 404: tracing (or the graph module) is not enabled in the host app.
 *  - 403: the loopback guard — graph data is only served to callers on
 *    the same machine (or with the admin token / a logged-in user).
 * Everything else falls back to the shared request-error wording.
 *
 * @param {Error & {status?: number, kind?: string, data?: any}} err
 * @param {string} what  e.g. "load the service topology"
 * @returns {{ title: string, message: string, kind: 'not-enabled'|'loopback'|'other' }}
 */
export function describeGraphError(err, what) {
  const serverMessage = extractServerMessage(err?.data) ?? extractServerMessage(err?.message)

  if (err?.status === 404) {
    return {
      kind: 'not-enabled',
      title: 'Graph data is not available yet',
      message:
        'The backend answered 404 (not found) for this graph. That usually ' +
        'means distributed tracing is switched off in your app, so there is ' +
        `nothing to draw. Set ${CONFIG_PROPERTIES.tracingEnabled}=true (and ` +
        `make sure ${CONFIG_PROPERTIES.graphEnabled} is not set to false) in ` +
        'your application configuration, restart the app, send it some ' +
        'requests, then try again.' +
        (serverMessage ? ` Server said: ${serverMessage}` : ''),
    }
  }

  if (err?.status === 403) {
    return {
      kind: 'loopback',
      title: 'Graph data is restricted to this machine',
      message:
        'For safety, APIScope only serves graph data to a caller on the ' +
        'same machine as the app (localhost), with the admin token, or to ' +
        'a logged-in user — and this request did not qualify. Open this ' +
        'page from the machine that runs the app, or log in, then try ' +
        'again.' +
        (serverMessage ? ` Server said: ${serverMessage}` : ''),
    }
  }

  if (isNetworkError(err)) {
    return { kind: 'other', ...describeRequestError(err, what) }
  }
  return { kind: 'other', ...describeRequestError(err, what) }
}
