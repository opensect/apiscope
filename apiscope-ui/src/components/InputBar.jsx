import { useEffect, useRef, useState } from 'react'
import { Loader2, Send, Square } from 'lucide-react'
import { LIMITS } from '../constants/config'

/**
 * Chat composer. When chat cannot work (backend unreachable, no chat
 * provider) the parent passes disabledReason: the box is disabled and the
 * reason is printed under it instead of letting the user send into a void.
 * While an answer streams, Send becomes Stop.
 */
export default function InputBar({ onSend, loading, onStop, disabledReason }) {
  const [value, setValue] = useState('')
  const textareaRef = useRef(null)
  const disabled = Boolean(disabledReason)

  const submit = () => {
    const question = value.trim()
    if (!question || loading || disabled) return
    setValue('')
    onSend(question)
  }

  const handleKeyDown = (event) => {
    // IME composition Enter confirms the candidate; it must not send.
    if (event.nativeEvent?.isComposing || event.isComposing) return
    if (event.key === 'Enter' && !event.shiftKey) {
      event.preventDefault()
      submit()
    }
  }

  useEffect(() => {
    const element = textareaRef.current
    if (!element) return
    element.style.height = 'auto'
    element.style.height = `${Math.min(element.scrollHeight, 140)}px`
  }, [value])

  const hasContent = value.trim().length > 0

  return (
    <div className="shrink-0 border-t border-line bg-ink-850/80 px-4 py-4 sm:px-6">
      <div className="mx-auto max-w-3xl">
        <div
          className={`flex items-end gap-3 rounded-2xl border bg-ink-800 px-4 py-3 transition-colors ${
            disabled
              ? 'border-line opacity-70'
              : 'border-line-strong focus-within:border-violet-500/60'
          }`}
        >
          <label htmlFor="apiscope-chat-input" className="sr-only">
            Ask a question about your API
          </label>
          <textarea
            id="apiscope-chat-input"
            ref={textareaRef}
            rows={1}
            maxLength={LIMITS.maxChatMessageChars}
            value={value}
            onChange={(event) => setValue(event.target.value)}
            onKeyDown={handleKeyDown}
            disabled={disabled}
            placeholder={disabled ? undefined : 'Ask about any API endpoint…'}
            className="max-h-36 min-w-0 flex-1 resize-none overflow-y-auto bg-transparent py-1 text-[15px] leading-relaxed text-slate-100 placeholder:text-slate-400 disabled:cursor-not-allowed"
          />
          {loading ? (
            <button
              type="button"
              onClick={onStop}
              className="inline-flex shrink-0 items-center gap-2 rounded-xl border border-line-strong bg-ink-750 px-3.5 py-2.5 text-sm font-semibold text-slate-100 transition-colors hover:border-red-500/50 hover:text-red-200"
            >
              <Square size={14} aria-hidden="true" />
              Stop
            </button>
          ) : (
            <button
              type="button"
              onClick={submit}
              disabled={disabled || !hasContent}
              aria-label="Send question"
              className={`inline-flex shrink-0 items-center gap-2 rounded-xl px-3.5 py-2.5 text-sm font-semibold transition-colors ${
                hasContent && !disabled
                  ? 'bg-violet-600 text-white shadow-sm shadow-violet-950/50 hover:bg-violet-500'
                  : 'cursor-not-allowed bg-white/5 text-slate-400'
              }`}
            >
              <Send size={15} aria-hidden="true" />
              Send
            </button>
          )}
        </div>
        {loading ? (
          <p className="mt-2 flex items-center justify-center gap-2 text-center text-xs text-slate-400">
            <Loader2 size={12} className="animate-spin" aria-hidden="true" />
            The AI is answering — press Stop to cancel.
          </p>
        ) : disabledReason ? (
          <p role="status" className="mt-2 text-center text-xs font-medium text-amber-200">
            {disabledReason}
          </p>
        ) : (
          <p className="mt-2 text-center text-xs text-slate-400">
            Press{' '}
            <kbd className="rounded bg-white/10 px-1.5 py-0.5 font-mono text-slate-200">Enter</kbd>{' '}
            to send ·{' '}
            <kbd className="rounded bg-white/10 px-1.5 py-0.5 font-mono text-slate-200">
              Shift+Enter
            </kbd>{' '}
            for a new line
          </p>
        )}
      </div>
    </div>
  )
}
