import { useMemo, useState } from 'react'
import { Binary, Bot, CheckCircle2, Search } from 'lucide-react'

/**
 * Searchable model list inside LLM settings: fetched from the provider
 * with the entered/configured key. Clicking a model fills the section's
 * model field with its exact id. Models matching the section's
 * capability sort first; capability badges and token limits come from
 * the backend payload only.
 */
export default function ModelPicker({ models, capability, selectedModel, onPick }) {
  const [filter, setFilter] = useState('')

  const visible = useMemo(() => {
    const needle = filter.trim().toLowerCase()
    const matches = needle
      ? models.filter((model) =>
          [model.id, model.displayName, model.description ?? '']
            .join(' ')
            .toLowerCase()
            .includes(needle),
        )
      : models
    const relevant = (model) =>
      capability === 'embedding' ? model.embedding : model.chat
    return [...matches].sort(
      (a, b) => Number(relevant(b)) - Number(relevant(a)),
    )
  }, [models, filter, capability])

  return (
    <div className="mt-3 rounded-xl border border-line bg-ink-950/60 p-3">
      <label className="flex items-center gap-2 rounded-lg border border-line-strong bg-ink-900 px-3 py-2">
        <Search size={14} className="shrink-0 text-slate-400" aria-hidden="true" />
        <span className="sr-only">Search models</span>
        <input
          type="search"
          value={filter}
          onChange={(event) => setFilter(event.target.value)}
          placeholder={`Search ${models.length} models…`}
          className="min-w-0 flex-1 bg-transparent text-sm text-slate-100 placeholder:text-slate-400 focus:outline-none"
        />
      </label>
      {visible.length === 0 ? (
        <p className="px-1 py-3 text-sm text-slate-400">
          No models match “{filter}”.
        </p>
      ) : (
        <ul className="scrollbar-thin mt-2 max-h-64 space-y-1.5 overflow-y-auto pr-1">
          {visible.map((model) => {
            const limits = [
              model.inputTokenLimit
                ? `input ${model.inputTokenLimit.toLocaleString()} tokens`
                : null,
              model.outputTokenLimit
                ? `output ${model.outputTokenLimit.toLocaleString()} tokens`
                : null,
            ]
              .filter(Boolean)
              .join(' · ')
            const selected = model.id === selectedModel
            return (
              <li key={model.id}>
                <button
                  type="button"
                  onClick={() => onPick(model.id)}
                  aria-pressed={selected}
                  className={`w-full rounded-lg border px-3 py-2 text-left transition-colors ${
                    selected
                      ? 'border-violet-500/60 bg-violet-600/15'
                      : 'border-line bg-ink-850 hover:border-violet-500/40'
                  }`}
                >
                  <span className="flex flex-wrap items-center gap-2">
                    <span className="text-sm font-semibold text-slate-100">
                      {model.displayName}
                    </span>
                    {model.chat && (
                      <span className="inline-flex items-center gap-1 rounded-full border border-line-strong bg-ink-800 px-2 py-0.5 text-xs text-slate-200">
                        <Bot size={12} aria-hidden="true" /> Chat
                      </span>
                    )}
                    {model.embedding && (
                      <span className="inline-flex items-center gap-1 rounded-full border border-line-strong bg-ink-800 px-2 py-0.5 text-xs text-slate-200">
                        <Binary size={12} aria-hidden="true" /> Embedding
                      </span>
                    )}
                    {(capability === 'embedding'
                      ? model.configuredEmbedding
                      : model.configuredChat) && (
                      <span className="inline-flex items-center gap-1 rounded-full border border-emerald-500/40 bg-emerald-500/10 px-2 py-0.5 text-xs text-emerald-200">
                        <CheckCircle2 size={12} aria-hidden="true" /> In use
                      </span>
                    )}
                  </span>
                  <span className="mt-1 flex flex-wrap items-center gap-2">
                    <code className="rounded bg-ink-800 px-2 py-0.5 font-mono text-xs text-violet-200">
                      {model.id}
                    </code>
                    {limits && (
                      <span className="text-xs text-slate-400">{limits}</span>
                    )}
                  </span>
                  {model.description && (
                    <span className="mt-1 block text-xs leading-relaxed text-slate-400">
                      {model.description}
                    </span>
                  )}
                </button>
              </li>
            )
          })}
        </ul>
      )}
      <p className="mt-2 px-1 text-xs text-slate-400">
        Click a model to fill the model field, then Save.
      </p>
    </div>
  )
}
