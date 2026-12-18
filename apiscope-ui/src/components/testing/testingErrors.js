import { CONFIG_PROPERTIES } from '../../constants/config'
import { aiServiceErrorCopy } from '../../utils/aiService'

/**
 * Plain-English explanations for API Testing failures. Each returns
 * { title, message } for display in a Notice — nothing fails silently.
 */

const EXECUTE_HINT =
  'For safety, API testing execute needs a loopback caller, the admin ' +
  'token, or a logged-in user. Open this page on the machine that runs ' +
  'the app (localhost), log in, or — only on a trusted network — set ' +
  `${CONFIG_PROPERTIES.flowAllowRemoteAccess}=true in your application ` +
  'configuration and restart.'

const MOCK_HINT =
  'For safety, mock-data generation needs a loopback caller, the admin ' +
  'token, or a logged-in user. Open this page on the machine that runs ' +
  'the app (localhost), log in, or — only on a trusted network — set ' +
  `${CONFIG_PROPERTIES.allowRemoteAdmin}=true in your application ` +
  'configuration and restart.'

/** Errors from POST /testing/execute (the test itself could not run). */
export function describeExecuteError(error) {
  if (error?.kind === 'network') {
    return {
      title: "Couldn't reach the backend",
      message:
        'The test request never reached the APIScope backend, so nothing was ' +
        'sent to your endpoint. Check that your Spring Boot app is running, ' +
        'then send again.',
    }
  }
  const { status, serverMessage, kind } = error ?? {}
  if (kind === 'timeout') {
    return {
      title: 'The test timed out waiting',
      message:
        'The backend did not answer in time, so this page gave up ' +
        'waiting. Your endpoint may be hanging or doing very slow ' +
        'work — check the application logs, then send again.',
    }
  }
  if (status === 429) {
    return {
      title: 'API testing is rate-limited',
      message:
        'Too many test requests in a short time, so this one was ' +
        'turned away (HTTP 429) and nothing was sent to your endpoint. ' +
        'Wait a little, then send again.' +
        (serverMessage ? ` Server said: ${serverMessage}` : ''),
    }
  }
  if (status === 403) {
    return {
      title: 'API testing is protected',
      message: EXECUTE_HINT + (serverMessage ? ` Server said: ${serverMessage}` : ''),
    }
  }
  if (status === 400) {
    return {
      title: 'The test request was rejected',
      message:
        (serverMessage
          ? `Server said: ${serverMessage} `
          : 'The backend could not accept this request. ') +
        'Check the endpoint, parameters, headers and body, then send again.',
    }
  }
  if (status === 502 && kind === 'timeout') {
    return {
      title: 'The endpoint timed out',
      message:
        'Your endpoint did not respond in time, so the test was abandoned. ' +
        'It may be hanging or doing very slow work — check the application ' +
        'logs, then send again.' +
        (serverMessage ? ` Server said: ${serverMessage}` : ''),
    }
  }
  if (status === 502) {
    return {
      title: "Couldn't connect to your endpoint",
      message:
        'The backend could not connect to the target endpoint. Your app may ' +
        'have stopped or be unreachable from itself — check that it is ' +
        'running, then send again.' +
        (serverMessage ? ` Server said: ${serverMessage}` : ''),
    }
  }
  if (status === 404) {
    return {
      title: 'API testing is not available',
      message:
        'The testing endpoint answered 404 (not found). The app may be ' +
        'running an older APIScope version without API testing.' +
        (serverMessage ? ` Server said: ${serverMessage}` : ''),
    }
  }
  return {
    title: 'The test could not be run',
    message:
      (status ? `The backend answered HTTP ${status}. ` : '') +
      (serverMessage ? `Server said: ${serverMessage} ` : '') +
      'Check the application logs, then send again.',
  }
}

/**
 * Errors from POST /testing/mock-data. Typed values are always kept.
 * `aiService` is the last known status block, used only to word the
 * unavailable/starting/disabled guidance for the current mode.
 */
export function describeMockError(error, aiService) {
  if (error?.kind === 'network') {
    return {
      title: "Couldn't reach the backend",
      message:
        'Mock data could not be generated because the backend did not ' +
        'answer. Your typed values are unchanged — check the app is ' +
        'running, then try generating again.',
    }
  }
  const { status, serverMessage, kind } = error ?? {}
  if (kind === 'timeout') {
    return {
      title: 'Mock data generation timed out',
      message:
        'The LLM did not answer in time, so nothing was filled in and ' +
        'your typed values are unchanged. A local model may be slow or ' +
        'stuck — check the provider, then try generating again.',
    }
  }
  if (kind === 'ai-service-unavailable') {
    const copy = aiServiceErrorCopy(aiService, serverMessage)
    return {
      title: copy.title,
      message:
        `${copy.message} Nothing was filled in and your typed values ` +
        'are unchanged — you can fill the fields in yourself meanwhile.',
      retry: true,
    }
  }
  if (status === 503 || kind === 'llm-not-configured') {
    return {
      title: 'No LLM is configured',
      // The server message names the missing provider/key and how to
      // configure it; there is no fallback, so nothing was filled in.
      message:
        (serverMessage
          ? `${serverMessage} `
          : 'Mock data is generated by the LLM only, and no LLM is ' +
            'configured, so nothing was filled in. ') +
        'Your typed values are unchanged — you can fill the fields in ' +
        'yourself meanwhile.',
      retry: false,
    }
  }
  if (status === 502 && kind === 'llm-invalid') {
    return {
      title: 'The LLM reply was not usable mock data',
      message:
        (serverMessage ? `${serverMessage} ` : '') +
        'Nothing was filled in and your typed values are unchanged — ' +
        'try generating again.',
    }
  }
  if (status === 502 && kind === 'llm-error') {
    return {
      title: 'The LLM could not generate mock data',
      message:
        (serverMessage ? `${serverMessage} ` : '') +
        'Nothing was filled in and your typed values are unchanged — ' +
        'check the provider, then try generating again.',
    }
  }
  if (status === 429) {
    return {
      title: 'Mock data is rate-limited',
      message:
        'Too many mock-data requests in a short time, so this one was ' +
        'turned away. Wait a little, then try again. Your typed values ' +
        'are unchanged.' +
        (serverMessage ? ` Server said: ${serverMessage}` : ''),
    }
  }
  if (status === 404) {
    return {
      title: 'Endpoint not recognised',
      message:
        'The backend does not know this endpoint, so it cannot generate ' +
        'mock data for it. It may have been removed since the list was ' +
        'loaded — refresh the endpoint list and pick it again. Your typed ' +
        'values are unchanged.' +
        (serverMessage ? ` Server said: ${serverMessage}` : ''),
    }
  }
  if (status === 403) {
    return {
      title: 'Mock data generation is protected',
      message: MOCK_HINT + (serverMessage ? ` Server said: ${serverMessage}` : ''),
    }
  }
  return {
    title: 'Mock data could not be generated',
    message:
      (status ? `The backend answered HTTP ${status}. ` : '') +
      (serverMessage ? `Server said: ${serverMessage} ` : '') +
      'Your typed values are unchanged — you can fill the fields in ' +
      'yourself, or try generating again.',
  }
}

/** What a target response status means, in one plain sentence. */
export function describeTargetStatus(status) {
  if (status >= 200 && status < 300) return 'Success — the endpoint accepted the request.'
  if (status >= 300 && status < 400) {
    return 'Redirect — the endpoint wants the client to go elsewhere (see the Location header).'
  }
  if (status === 401 || status === 403) {
    return 'Not allowed — the endpoint rejected the request as unauthenticated or forbidden. Check the bearer token / Authorization header.'
  }
  if (status === 404) return 'Not found — no resource matched this URL and parameters.'
  if (status >= 400 && status < 500) {
    return 'Client error — the endpoint rejected the request as invalid. The body below usually says which field is wrong.'
  }
  if (status >= 500) {
    return 'Server error — the endpoint itself failed while handling the request. Check the application logs; the body below is what it returned.'
  }
  return 'The endpoint responded with this status.'
}
