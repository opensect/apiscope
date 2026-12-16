import { useEffect, useMemo, useRef, useState } from 'react'
import { AlertTriangle, Loader2, RefreshCw, Search, X } from 'lucide-react'
import { useLlmModels } from '../../hooks/useLlmModels'
import { providerLabel } from '../../constants/providers'
import ModelRow from './ModelRow'

/**
 * "Available models" dialog: lists what the configured API key for the
 * chosen provider can actually use (from GET /apiscope/api/llm/models),
 * so exact model ids can be copied into apiscope.llm.chat-model /
 * embedding-model instead of guessed. Provider tabs come from the
 * status payload (chat + embedding providers); loading, empty,
 * missing-key, and error states are all plain English with retry.
 */
export default function ModelCatalogPanel({ providers, onClose }) {
  const [provider, setProvider] = useState(providers[0])
  const [filter, setFilter] = useState('')
  const { phase, data, error, retry } = useLlmModels(provider, true)
  const closeRef = useRef(null)

  useEffect(() => {
    closeRef.current?.focus()
    const onKey = (event) => {
      if (event.key === 'Escape') onClose()
    }
    document.addEventListener('keydown', onKey)
    return () => document.removeEventListener('keydown', onKey)
  }, [onClose])

  const visibleModels = useMemo(() => {
    if (!data) return []
    const needle = filter.trim().toLowerCase()
    if (!needle) return data.models
    return data.models.filter((model) =>
      [model.id, model.displayName, model.description ?? '']
        .join(' ')
        .toLowerCase()
        .includes(needle),
    )
  }, [data, filter])

  const label = providerLabel(provider) ?? provider

  return (
    <div
      className="fixed inset-0 z-50 flex items-start justify-center bg-black/60 p-4 sm:items-center"
      onClick={onClose}
    >
      <div
        role="dialog"
        aria-modal="true"
        aria-label={`Available ${label} models`}
        className="flex max-h-[90vh] w-full max-w-2xl flex-col rounded-2xl border border-line-strong bg-ink-900 shadow-2xl"
        onClick={(event) => event.stopPropagation()}
      >
        <div className="flex items-start gap-3 border-b border-line px-5 py-4">
          <div className="min-w-0 flex-1">
            <h2 className="text-base font-semibold text-slate-100">
              Available {label} models
            </h2>
            <p className="mt-0.5 text-sm text-slate-400">
              Models your configured API key can use. Copy an exact id into{' '}
              <code className="font-mono text-xs">apiscope.llm.chat-model</code> or{' '}
              <code className="font-mono text-xs">apiscope.llm.embedding-model</code>.
            </p>
            {providers.length > 1 && (
              <div className="mt-3 flex flex-wrap gap-2" role="tablist" aria-label="Provider">
                {providers.map((name) => (
                  <button
                    key={name}
                    type="button"
                    role="tab"
                    aria-selected={name === provider}
                    onClick={() => {
                      setProvider(name)
                      setFilter('')
                    }}
                    className={`rounded-full border px-3 py-1 text-xs font-semibold transition-colors ${
                      name === provider
                        ? 'border-violet-500/60 bg-violet-500/15 text-violet-100'
                        : 'border-line-strong bg-ink-800 text-slate-300 hover:text-white'
                    }`}
                  >
                    {providerLabel(name) ?? name}
                  </button>
                ))}
              </div>
            )}
          </div>
          <button
            ref={closeRef}
            type="button"
            onClick={onClose}
            aria-label="Close available models"
            className="rounded-lg p-1.5 text-slate-300 transition-colors hover:bg-white/10 hover:text-white"
          >
            <X size={18} aria-hidden="true" />
          </button>
        </div>

        <div className="min-h-0 flex-1 overflow-y-auto px-5 py-4">
          {phase === 'loading' && (
            <p className="flex items-center gap-2 text-sm text-slate-300" role="status">
              <Loader2 size={16} className="animate-spin" aria-hidden="true" />
              Asking {label} which models your API key can use…
            </p>
          )}

          {phase === 'error' && (
            <div role="alert" className="rounded-xl border border-red-500/40 bg-red-500/10 px-4 py-3">
              <p className="flex items-start gap-2 text-sm text-red-100">
                <AlertTriangle size={16} className="mt-0.5 shrink-0" aria-hidden="true" />
                <span>{error?.message ?? 'The model list could not be loaded.'}</span>
              </p>
              <button
                type="button"
                onClick={retry}
                className="mt-3 inline-flex items-center gap-1.5 rounded-full border border-line-strong bg-ink-800 px-3 py-1.5 text-xs font-semibold text-slate-200 transition-colors hover:text-white"
              >
                <RefreshCw size={13} aria-hidden="true" /> Try again
              </button>
            </div>
          )}

          {phase === 'ready' && data && (
            <>
              <div className="mb-3 flex flex-wrap items-center gap-3">
                <label className="inline-flex min-w-52 flex-1 items-center gap-2 rounded-full border border-line-strong bg-ink-800 px-3 py-1.5">
                  <Search size={14} className="shrink-0 text-slate-400" aria-hidden="true" />
                  <span className="sr-only">Filter models</span>
                  <input
                    type="search"
                    value={filter}
                    onChange={(event) => setFilter(event.target.value)}
                    placeholder="Filter by name or id…"
                    className="w-full bg-transparent text-sm text-slate-100 outline-none placeholder:text-slate-500"
                  />
                </label>
                <span className="text-xs text-slate-400">
                  {visibleModels.length} of {data.models.length} models
                </span>
              </div>
              {data.models.length === 0 ? (
                <p className="text-sm text-slate-300">
                  {label} returned no models for this API key. Check that the key
                  belongs to a project with model access, then try again.
                </p>
              ) : visibleModels.length === 0 ? (
                <p className="text-sm text-slate-300">
                  No models match “{filter}”. Clear the filter to see all{' '}
                  {data.models.length}.
                </p>
              ) : (
                <ul className="flex flex-col gap-2">
                  {visibleModels.map((model) => (
                    <ModelRow key={model.id} model={model} />
                  ))}
                </ul>
              )}
            </>
          )}
        </div>
      </div>
    </div>
  )
}
