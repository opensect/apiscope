import { ArrowRight, BookOpen, Code2, Globe, Sparkles, Zap } from 'lucide-react'
import { SUGGESTIONS } from '../constants/suggestions'

const ICONS = [Zap, Code2, BookOpen, Globe, Sparkles, ArrowRight]

/**
 * Chat empty state. The hero copy is passed in by AiChat so it always
 * matches reality — it only claims endpoints are indexed when the status
 * endpoint says the index is ready. Chips are disabled (with the reason
 * shown) when chat cannot work at all.
 */
export default function SuggestionChips({ onSelect, heroText, disabledReason }) {
  const disabled = Boolean(disabledReason)
  return (
    <div className="mx-auto flex w-full max-w-3xl flex-col items-center px-4 py-10 sm:px-6">
      <div className="mb-8 text-center">
        <div className="mx-auto mb-4 flex h-16 w-16 items-center justify-center rounded-2xl border border-violet-500/30 bg-violet-600/15">
          <Sparkles size={28} className="text-violet-300" aria-hidden="true" />
        </div>
        <h2 className="text-2xl font-bold tracking-tight text-white">
          What can I help you with?
        </h2>
        <p className="mx-auto mt-3 max-w-xl text-[15px] leading-relaxed text-slate-300">
          {heroText}
        </p>
        {disabledReason && (
          <p role="status" className="mt-3 text-sm font-medium text-amber-200">
            {disabledReason}
          </p>
        )}
      </div>

      <div className="grid w-full max-w-2xl grid-cols-1 gap-3 sm:grid-cols-2">
        {SUGGESTIONS.map((suggestion, index) => {
          const Icon = ICONS[index % ICONS.length]
          return (
            <button
              key={suggestion}
              type="button"
              onClick={() => onSelect(suggestion)}
              disabled={disabled}
              className="group flex items-start gap-3 rounded-xl border border-line bg-ink-800 px-4 py-4 text-left text-[15px] text-slate-200 transition-colors hover:border-violet-500/50 hover:bg-violet-600/10 hover:text-white disabled:cursor-not-allowed disabled:opacity-50 disabled:hover:border-line disabled:hover:bg-ink-800"
            >
              <span className="mt-0.5 flex h-8 w-8 shrink-0 items-center justify-center rounded-lg border border-violet-500/30 bg-violet-600/10">
                <Icon size={15} className="text-violet-300" aria-hidden="true" />
              </span>
              <span className="flex-1 leading-snug">{suggestion}</span>
              <ArrowRight
                size={15}
                className="mt-1 shrink-0 text-slate-400 transition-transform group-hover:translate-x-0.5 group-hover:text-violet-300"
                aria-hidden="true"
              />
            </button>
          )
        })}
      </div>

      {!disabled && (
        <p className="mt-8 text-sm text-slate-400">Or type your own question below.</p>
      )}
    </div>
  )
}
