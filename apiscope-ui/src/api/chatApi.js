import { CHAT_STREAM_URL } from '../constants/apiUrls'
import { createSseParser } from './sse'
import { extractServerMessage } from '../utils/errors'
import { PROVIDER_NAMES_TEXT } from '../constants/providers'
import { LIMITS } from '../constants/config'
import { aiServiceErrorCopy } from '../utils/aiService'

/**
 * Sends a question to POST /apiscope/api/chat/stream and streams the answer
 * token-by-token (SSE events: token / done / error).
 *
 * Exactly one of onDone / onError / onAbort is called, once.
 * onError receives { title, message } in plain English — the caller shows
 * it in the conversation; nothing is only logged to the console.
 *
 * @param {string} question
 * @param {Array<{ role: string, content: string }>} history
 *   Recent turns so follow-ups retrieve correctly (may be empty).
 * @param {{
 *   onToken: (token: string) => void,
 *   onSources: (sources: Array<{ method: string, path: string }>) => void,
 *   onDone: () => void,
 *   onError: (error: { title: string, message: string }) => void,
 *   onAbort: () => void,
 *   aiService?: object | null,  // last known status block, for copy
 * }} handlers
 * @returns {() => void} abort — cancels the stream
 */
export function sendChatMessageStream(question, history, { onToken, onSources, onDone, onError, onAbort, aiService }) {
  const controller = new AbortController()
  let settled = false
  let receivedToken = false
  let timedOut = false
  // Inactivity timeout: reset on every chunk, so a slow-but-streaming
  // answer is never cut off, but a hung provider does not spin forever.
  let inactivityTimer = null
  const armInactivityTimer = () => {
    clearTimeout(inactivityTimer)
    inactivityTimer = setTimeout(() => {
      timedOut = true
      controller.abort()
    }, LIMITS.chatInactivityTimeoutMs)
  }
  armInactivityTimer()

  const settle = (fn, arg) => {
    if (settled) return
    settled = true
    clearTimeout(inactivityTimer)
    fn(arg)
  }

  const fail = (title, message) => settle(onError, { title, message })

  fetch(CHAT_STREAM_URL, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'text/event-stream' },
    body: JSON.stringify({ question, history: history ?? [] }),
    signal: controller.signal,
  })
    .then(async (response) => {
      if (!response.ok) {
        const bodyText = await response.text().catch(() => '')
        const serverMessage = extractServerMessage(bodyText)
        let kind = null
        try {
          kind = JSON.parse(bodyText)?.kind ?? null
        } catch {
          // Plain-text error body; status alone decides the wording.
        }
        if (response.status === 404) {
          fail(
            'AI Chat is not available',
            'The chat endpoint answered 404 (not found). The APIScope chat backend ' +
              'may not be enabled in this app, or the app is running an older version.' +
              (serverMessage ? ` Server said: ${serverMessage}` : ''),
          )
        } else if (response.status === 401 || response.status === 403) {
          fail(
            'AI Chat is protected',
            'The backend refused the chat request (' +
              `${response.status} — not allowed). Chat needs a loopback caller, ` +
              'the admin token, or a logged-in user — this is not a provider ' +
              'problem. Open this page on the machine that runs the app ' +
              '(localhost) or log in, then retry.' +
              (serverMessage ? ` Server said: ${serverMessage}` : ''),
          )
        } else if (response.status === 429) {
          fail(
            'Too many questions at once',
            'Chat is rate-limited and this question was turned away ' +
              '(HTTP 429). Wait a little, then retry.' +
              (serverMessage ? ` Server said: ${serverMessage}` : ''),
          )
        } else if (kind === 'index-not-ready') {
          fail(
            'The knowledge index is not ready yet',
            (serverMessage ? `${serverMessage} ` : '') +
              'Check the banner at the top of AI Chat for the index state, then retry.',
          )
        } else if (kind === 'llm-not-configured') {
          fail(
            'No chat provider is configured',
            (serverMessage ? `${serverMessage} ` : '') +
              'Configure one in the LLM settings (gear icon), then retry.',
          )
        } else if (kind === 'ai-service-unavailable' || response.status === 503) {
          const copy = aiServiceErrorCopy(aiService, serverMessage)
          fail(
            copy.title,
            `${copy.message} Explorer, API Testing and Flow still work.`,
          )
        } else if (kind === 'llm-error' || response.status === 502) {
          fail(
            'The AI model could not answer',
            (serverMessage
              ? `${serverMessage} `
              : 'The chat provider failed while answering. ') +
              `Check the banner at the top of AI Chat — the provider (${PROVIDER_NAMES_TEXT}) ` +
              'may be stopped, unreachable, or its API key invalid — then retry.',
          )
        } else {
          fail(
            'The AI could not answer',
            `The backend failed while answering (HTTP ${response.status}). ` +
              (serverMessage ? `Server said: ${serverMessage} ` : '') +
              'Check the banner at the top of AI Chat and the application logs, then retry.',
          )
        }
        return
      }

      const contentType = response.headers.get('content-type') ?? ''
      if (!response.body || !contentType.includes('text/event-stream')) {
        fail(
          'Unexpected response from the chat backend',
          'The chat endpoint replied, but not with a stream of answer tokens. ' +
            'This can happen when a proxy or security filter intercepts the request. ' +
            'Check the application logs, then retry.',
        )
        return
      }

      const parser = createSseParser((eventName, data) => {
        if (eventName === 'token') {
          receivedToken = true
          onToken(data)
        } else if (eventName === 'sources') {
          // Endpoint references for this answer; may arrive at any point.
          try {
            const parsed = JSON.parse(data)
            if (Array.isArray(parsed)) {
              onSources(
                parsed.filter(
                  (source) =>
                    typeof source?.method === 'string' &&
                    typeof source?.path === 'string',
                ),
              )
            }
          } catch {
            // Malformed sources must not break the answer itself.
          }
        } else if (eventName === 'done') {
          settle(onDone)
        } else if (eventName === 'error') {
          // Backend sends JSON { error, kind } (e.g. 'llm-error',
          // 'ai-service-unavailable').
          let serverMessage = extractServerMessage(data)
          let kind = null
          try {
            kind = JSON.parse(data)?.kind ?? null
          } catch {
            serverMessage = serverMessage ?? (data.trim() || null)
          }
          if (kind === 'ai-service-unavailable') {
            const copy = aiServiceErrorCopy(aiService, serverMessage)
            fail(
              copy.title,
              `${copy.message} Explorer, API Testing and Flow still work.`,
            )
            return
          }
          fail(
            kind === 'index-not-ready'
              ? 'The knowledge index is not ready yet'
              : kind === 'llm-not-configured'
                ? 'No chat provider is configured'
                : kind === 'llm-error'
                  ? 'The AI model could not answer'
                  : 'The AI could not answer',
            (serverMessage
              ? `${serverMessage} `
              : 'The backend reported an error while generating the answer. ') +
              'Check the banner at the top of AI Chat (index and providers), fix the cause, then retry.',
          )
        }
      })

      const reader = response.body.getReader()
      const decoder = new TextDecoder()
      for (;;) {
        const { done, value } = await reader.read()
        if (done) break
        armInactivityTimer()
        parser.push(decoder.decode(value, { stream: true }))
        if (settled) {
          // 'done' or 'error' event arrived — stop reading the stream.
          await reader.cancel().catch(() => {})
          return
        }
      }
      parser.push(decoder.decode())
      parser.flush()

      if (!settled) {
        // Stream closed without a done/error event.
        if (receivedToken) {
          fail(
            'The answer was cut off',
            'The connection closed before the AI finished answering, so the text ' +
              'above may be incomplete. Retry to get the full answer.',
          )
        } else {
          fail(
            'No answer received',
            'The backend closed the connection without sending an answer. ' +
              'Check the banner at the top of AI Chat (index and providers) and the application logs, then retry.',
          )
        }
      }
    })
    .catch((err) => {
      if (timedOut) {
        fail(
          'The AI stopped responding',
          `No answer text arrived for ${Math.round(LIMITS.chatInactivityTimeoutMs / 1000)} ` +
            'seconds, so the question was given up on. The provider may be ' +
            'hanging — check the banner at the top of AI Chat and the application logs, then retry.',
        )
      } else if (err?.name === 'AbortError') {
        settle(onAbort)
      } else {
        fail(
          "Couldn't reach the backend",
          'The chat request never reached the APIScope backend. Check that your ' +
            'Spring Boot app is still running, then retry.',
        )
      }
    })

  return () => controller.abort()
}
