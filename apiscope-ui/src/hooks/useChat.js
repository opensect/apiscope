import { useCallback, useEffect, useRef, useState } from 'react'
import { sendChatMessageStream } from '../api/chatApi'
import { useStatus } from './useStatus'
import { LIMITS } from '../constants/config'
import { truncateWithNotice } from '../utils/bodyText'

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
  const abortRef = useRef(null) // { generation, abort }
  const generationRef = useRef(0)
  const loadingRef = useRef(false)
  const { status, refresh: refreshStatus } = useStatus()
  // Last known aiService block, for error copy only. A ref, so the
  // 10s status poll does not recreate the streaming callbacks.
  const aiServiceRef = useRef(null)
  useEffect(() => {
    aiServiceRef.current = status?.aiService ?? null
  }, [status?.aiService])

  useEffect(
    () => () => {
      generationRef.current += 1
      abortRef.current?.abort()
    },
    [],
  )

  /** Last ~4 turns (user+assistant), trimmed, for follow-up retrieval. */
  const buildHistory = useCallback((priorMessages) => {
    return priorMessages
      .filter((msg) => msg.content?.trim() && !msg.error)
      .map((msg) => ({
        role: msg.role,
        // The "(Answer stopped.)" marker is UI-only; never send it back
        // as if the model had said it.
        content: msg.content
          .replace(/\n\n\*\(Answer stopped\.\)\*$/, '')
          .replace(/^\*\(Answer stopped before any text arrived\.\)\*$/, '')
          .trim(),
      }))
      .filter((msg) => msg.content)
      .slice(-LIMITS.chatHistoryTurns * 2)
      .map((msg) => ({
        role: msg.role,
        content: msg.content.slice(0, LIMITS.chatHistoryContentChars),
      }))
  }, [])

  const streamInto = useCallback(
    (assistantId, question, history) => {
      const generation = ++generationRef.current
      const isCurrent = () => generationRef.current === generation
      loadingRef.current = true
      setLoading(true)
      const finish = () => {
        if (!isCurrent()) return
        loadingRef.current = false
        setLoading(false)
      }

      const updateAssistant = (patch) =>
        setMessages((prev) =>
          prev.map((msg) => (msg.id === assistantId ? { ...msg, ...patch(msg) } : msg)),
        )

      const abort = sendChatMessageStream(question, history, {
        aiService: aiServiceRef.current,
        onToken: (token) => {
          if (!isCurrent()) return
          updateAssistant((msg) =>
            msg.content.length > LIMITS.maxChatMessageChars
              ? {} // already capped (notice appended); keep no more
              : {
                  content: truncateWithNotice(
                    msg.content + token,
                    LIMITS.maxChatMessageChars,
                  ),
                },
          )
        },
        onSources: (sources) => {
          if (isCurrent()) updateAssistant(() => ({ sources }))
        },
        onDone: () => {
          if (!isCurrent()) return
          finish()
          updateAssistant((msg) =>
            msg.content.trim()
              ? {}
              : {
                  error: {
                    title: 'The AI returned an empty answer',
                    message:
                      'No text came back. This often means no indexed endpoints ' +
                      'matched the question, or the model is not responding. Check ' +
                      'the banner at the top of AI Chat for the index/provider ' +
                      'state, then retry.',
                    question,
                  },
                },
          )
        },
        onError: ({ title, message }) => {
          if (!isCurrent()) return
          finish()
          updateAssistant(() => ({ error: { title, message, question } }))
          // The failure may be an index/provider/backend problem — refresh
          // the status so the chat health banner explains it immediately.
          refreshStatus()
        },
        onAbort: () => {
          if (!isCurrent()) return
          finish()
          updateAssistant((msg) => ({
            stopped: true,
            content: msg.content.trim()
              ? `${msg.content}\n\n*(Answer stopped.)*`
              : '*(Answer stopped before any text arrived.)*',
          }))
        },
      })
      abortRef.current = { generation, abort }
    },
    [refreshStatus],
  )

  const sendMessage = useCallback(
    (question) => {
      const trimmed = question.trim()
      // Never start a second stream over a running one: the old stream's
      // callbacks would corrupt the new answer's loading state. Callers
      // queue/reject visibly instead (see AiChat pending question).
      if (!trimmed || loadingRef.current) return false
      const assistant = newMessage('assistant', '')
      const history = buildHistory(messages)
      setMessages((prev) => [...prev, newMessage('user', trimmed), assistant])
      streamInto(assistant.id, trimmed, history)
      return true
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

  const stopGenerating = useCallback(() => abortRef.current?.abort(), [])

  return { messages, loading, sendMessage, retryMessage, stopGenerating }
}
