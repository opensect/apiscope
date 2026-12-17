import { CONFIG_PROPERTIES } from '../../constants/config'
import { describeRequestError, extractServerMessage, isNetworkError } from '../../utils/errors'

/**
 * Plain-English explanation for a failed graph request.
 *
 *  - 404: depends on the resource — topology/traffic need tracing on;
 *    beans/database only need the graph module (tracing is irrelevant).
 *  - 403: graph reads are loopback-only. The admin token, logging in,
 *    and allow-remote-access do NOT broaden read access (that setting
 *    only affects execute endpoints), so the copy must not suggest them.
 *
 * @param {Error} err
 * @param {string} what  e.g. "load the service topology"
 * @param {'traffic'|'graph'} [resource]
 */
export function describeGraphError(err, what, resource = 'graph') {
  const serverMessage = extractServerMessage(err?.data) ?? extractServerMessage(err?.message)

  if (err?.status === 404) {
    return {
      kind: 'not-enabled',
      title: 'Graph data is not available yet',
      message:
        (resource === 'traffic'
          ? 'The backend answered 404 (not found) for this graph. That usually ' +
            'means distributed tracing is switched off in your app, so there is ' +
            `nothing to draw. Set ${CONFIG_PROPERTIES.tracingEnabled}=true (and ` +
            `make sure ${CONFIG_PROPERTIES.graphEnabled} is not set to false) in ` +
            'your application configuration, restart the app, send it some ' +
            'requests, then try again.'
          : 'The backend answered 404 (not found) for this graph. That usually ' +
            'means the graph module is switched off in your app. Make sure ' +
            `${CONFIG_PROPERTIES.graphEnabled} is not set to false in your ` +
            'application configuration, restart the app, then try again.') +
        (serverMessage ? ` Server said: ${serverMessage}` : ''),
    }
  }

  if (err?.status === 403) {
    return {
      kind: 'loopback',
      title: 'Graph data is loopback-only',
      message:
        'For safety, APIScope only serves graph data to a caller on the ' +
        'same machine as the app (localhost). The admin token, logging ' +
        `in, and ${CONFIG_PROPERTIES.flowAllowRemoteAccess} do not change ` +
        'this — that setting only affects starting traces/tests, not ' +
        'reading graph data. Open this page from the machine that runs ' +
        'the app, then try again.' +
        (serverMessage ? ` Server said: ${serverMessage}` : ''),
    }
  }

  if (err?.kind === 'timeout') {
    return {
      kind: 'other',
      title: `Couldn't ${what}`,
      message:
        'The backend did not answer in time. It may be busy — wait a ' +
        'moment, then try again.',
    }
  }

  if (isNetworkError(err)) {
    return { kind: 'other', ...describeRequestError(err, what) }
  }
  return { kind: 'other', ...describeRequestError(err, what) }
}
