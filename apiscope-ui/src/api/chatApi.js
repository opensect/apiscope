import { CHAT_STREAM_URL } from '../constants/apiUrls'
import { createSseParser } from './sse'
import { extractServerMessage } from '../utils/errors'
import { PROVIDER_NAMES_TEXT } from '../constants/providers'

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
 * }} handlers
 * @returns {() => void} abort — cancels the stream
 */
export function sendChatMessageStream(question, history, { onToken, onSources, onDone, onError, onAbort }) {
  const controller = new AbortController()
  let settled = false
  let receivedToken = false

  const settle = (fn, arg) => {
    if (settled) return
    settled = true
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
        const serverMessage = extractServerMessage(await response.text().catch(() => ''))
        if (response.status === 404) {
          fail(
            'AI Chat is not available',
            'The chat endpoint answered 404 (not found). The APIScope chat backend ' +
              'may not be enabled in this app, or the app is running an older version.' +
              (serverMessage ? ` Server said: ${serverMessage}` : ''),
          )
        } else {
          fail(
            'The AI could not answer',
            `The backend failed while answering (HTTP ${response.status}). ` +
              (serverMessage ? `Server said: ${serverMessage} ` : '') +
              'Check the status above — a common cause is the chat provider ' +
              `(${PROVIDER_NAMES_TEXT}) being stopped or not configured — then retry.`,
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
          const serverMessage = extractServerMessage(data) ?? (data.trim() || null)
          fail(
            'The AI could not answer',
            (serverMessage
              ? `Server said: ${serverMessage} `
              : 'The backend reported an error while generating the answer. ') +
              'Check the status above (index and providers), fix the cause, then retry.',
          )
        }
      })

      const reader = response.body.getReader()
      const decoder = new TextDecoder()
      for (;;) {
        const { done, value } = await reader.read()
        if (done) break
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
              'Check the status above (index and providers) and the application logs, then retry.',
          )
        }
      }
    })
    .catch((err) => {
      if (err?.name === 'AbortError') {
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
