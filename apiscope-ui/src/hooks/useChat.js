import { useCallback, useEffect, useRef, useState } from 'react'
import { sendChatMessageStream } from '../api/chatApi'
import { useStatus } from './useStatus'
import { LIMITS } from '../constants/config'

let nextMessageId = 1
const newMessage = (role, content) => ({
  id: nextMessageId++,
  role,
  content,
  timestamp: new Date().toISOString(),
  error: null, // { title, message, question } on failed assistant messages
  sources: [], // [{ method, path }] endpoint references for assistant answers
  stopped: false,
})

/**
 * AI chat state with streaming answers.
 *
 * Failures are first-class messages: a failed answer keeps whatever text
 * already streamed, gains an error box, and can be retried in place
 * (retryMessage resends the original question). Nothing fails silently.
 */
export function useChat() {
  const [messages, setMessages] = useState([])
  const [loading, setLoading] = useState(false)
  const abortRef = useRef(null)
  const { refresh: refreshStatus } = useStatus()

  useEffect(() => () => abortRef.current?.(), [])

  /** Last ~4 turns (user+assistant), trimmed, for follow-up retrieval. */
  const buildHistory = useCallback((priorMessages) => {
    return priorMessages
      .filter((msg) => msg.content?.trim() && !msg.error)
      .slice(-LIMITS.chatHistoryTurns * 2)
      .map((msg) => ({
        role: msg.role,
        content: msg.content.trim().slice(0, LIMITS.chatHistoryContentChars),
      }))
  }, [])

  const streamInto = useCallback(
    (assistantId, question, history) => {
      abortRef.current?.()
      setLoading(true)

      const updateAssistant = (patch) =>
        setMessages((prev) =>
          prev.map((msg) => (msg.id === assistantId ? { ...msg, ...patch(msg) } : msg)),
        )

      abortRef.current = sendChatMessageStream(question, history, {
        onToken: (token) =>
          updateAssistant((msg) => ({ content: msg.content + token })),
        onSources: (sources) => updateAssistant(() => ({ sources })),
        onDone: () => {
          setLoading(false)
          updateAssistant((msg) =>
            msg.content.trim()
              ? {}
              : {
                  error: {
                    title: 'The AI returned an empty answer',
                    message:
                      'No text came back. This often means no indexed endpoints ' +
                      'matched the question, or the model is not responding. Check ' +
                      'the Knowledge index and provider status above, then retry.',
                    question,
                  },
                },
          )
        },
        onError: ({ title, message }) => {
          setLoading(false)
          updateAssistant(() => ({ error: { title, message, question } }))
          // The failure may be an index/provider/backend problem — refresh the
          // status strip and chat banner so they explain it immediately.
          refreshStatus()
        },
        onAbort: () => {
          setLoading(false)
          updateAssistant((msg) => ({
            stopped: true,
            content: msg.content.trim()
              ? `${msg.content}\n\n*(Answer stopped.)*`
              : '*(Answer stopped before any text arrived.)*',
          }))
        },
      })
    },
    [refreshStatus],
  )

  const sendMessage = useCallback(
    (question) => {
      const trimmed = question.trim()
      if (!trimmed) return
      const assistant = newMessage('assistant', '')
      const history = buildHistory(messages)
      setMessages((prev) => [...prev, newMessage('user', trimmed), assistant])
      streamInto(assistant.id, trimmed, history)
    },
    [streamInto, buildHistory, messages],
  )

  /** Resends the question behind a failed answer, replacing it in place. */
  const retryMessage = useCallback(
    (messageId) => {
      const failed = messages.find((msg) => msg.id === messageId)
      if (!failed?.error?.question || loading) return
      const question = failed.error.question
      const failedIndex = messages.findIndex((msg) => msg.id === messageId)
      // History is the turns before this question (it is resent separately).
      const prior =
        failedIndex > 0 && messages[failedIndex - 1].role === 'user'
          ? messages.slice(0, failedIndex - 1)
          : messages.slice(0, failedIndex)
      setMessages((prev) =>
        prev.map((msg) =>
          msg.id === messageId
            ? { ...msg, content: '', error: null, sources: [], stopped: false, timestamp: new Date().toISOString() }
            : msg,
        ),
      )
      streamInto(messageId, question, buildHistory(prior))
    },
    [messages, loading, streamInto, buildHistory],
  )

  const stopGenerating = useCallback(() => abortRef.current?.(), [])

  return { messages, loading, sendMessage, retryMessage, stopGenerating }
}
