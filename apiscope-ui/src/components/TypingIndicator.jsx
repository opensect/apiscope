import { Bot } from 'lucide-react'

/** Shown while waiting for the first streamed token. */
export default function TypingIndicator() {
  return (
    <div className="flex items-end gap-3" role="status" aria-label="The AI is thinking">
      <div
        className="flex h-9 w-9 shrink-0 items-center justify-center rounded-full border border-line-strong bg-ink-750"
        aria-hidden="true"
      >
        <Bot size={16} className="text-violet-300" />
      </div>
      <div className="rounded-2xl rounded-tl-sm border border-line bg-ink-800 px-4 py-3.5">
        <div className="flex items-center gap-1.5" aria-hidden="true">
          {['[animation-delay:0ms]', '[animation-delay:200ms]', '[animation-delay:400ms]'].map(
            (delayClass) => (
              <span
                key={delayClass}
                className={`typing-dot block h-2 w-2 rounded-full bg-violet-400 ${delayClass}`}
              />
            ),
          )}
        </div>
      </div>
      <span className="mb-1 text-sm text-slate-300">Thinking…</span>
    </div>
  )
}
