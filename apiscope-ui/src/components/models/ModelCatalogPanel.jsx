import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { AlertTriangle, Loader2, RefreshCw, Search, X } from 'lucide-react'
import { useLlmModels } from '../../hooks/useLlmModels'
import { providerLabel } from '../../constants/providers'
import ModelRow from './ModelRow'
import { aiServiceErrorCopy, describeAiService } from '../../utils/aiService'

/**
 * "Available models" dialog: lists what the configured API key for the
 * chosen provider can actually use (from GET /apiscope/api/llm/models),
 * so exact model ids can be picked in the LLM settings instead of
 * guessed. Provider tabs come from the
 * status payload (chat + embedding providers); loading, empty,
 * missing-key, and error states are all plain English with retry.
 */
export default function ModelCatalogPanel({ providers, aiService, onClose }) {
  const [provider, setProvider] = useState(providers[0])
  const [filter, setFilter] = useState('')
  const { phase, data, error, retry } = useLlmModels(provider, true)
  const closeRef = useRef(null)
  const dialogRef = useRef(null)
  const onCloseRef = useRef(onClose)
  useLayoutEffect(() => {
    onCloseRef.current = onClose
  })

  // Focus once on mount, trap Tab inside, restore focus on unmount.
  // (Deliberately not keyed on onClose: status polls must not refocus.)
  useEffect(() => {
    const previouslyFocused = document.activeElement
    closeRef.current?.focus()
    const onKey = (event) => {
      if (event.key === 'Escape') {
        onCloseRef.current()
        return
      }
      if (event.key !== 'Tab' || !dialogRef.current) return
      const focusable = dialogRef.current.querySelectorAll(
        'button, input, [href], [tabindex]:not([tabindex="-1"])',
      )
      if (focusable.length === 0) return
      const first = focusable[0]
      const last = focusable[focusable.length - 1]
      if (event.shiftKey && document.activeElement === first) {
        event.preventDefault()
        last.focus()
      } else if (!event.shiftKey && document.activeElement === last) {
        event.preventDefault()
        first.focus()
      }
    }
    document.addEventListener('keydown', onKey)
    return () => {
      document.removeEventListener('keydown', onKey)
      previouslyFocused?.focus?.()
    }
  }, [])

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

  const aiErrorCopy =
    error?.kind === 'ai-service-unavailable' ||
    (error?.status === 503 && describeAiService(aiService))
      ? aiServiceErrorCopy(aiService, error?.serverMessage)
      : null
  const label = providerLabel(provider) ?? provider
  const isOllama = provider === 'ollama'
  const accessText = isOllama
    ? 'Models installed on your Ollama server'
    : 'Models your configured API key can use'

  return (
    <div
      className="fixed inset-0 z-50 flex items-start justify-center bg-black/60 p-4 sm:items-center"
      onClick={onClose}
    >
      <div
        ref={dialogRef}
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
              {accessText}. Pick an exact id in the LLM settings (gear
              icon) for chat or embeddings.
            </p>
            {providers.length > 1 && (
              <div
                className="mt-3 flex flex-wrap gap-2"
                role="tablist"
                aria-label="Provider"
                onKeyDown={(event) => {
                  const index = providers.indexOf(provider)
                  let next = null
                  if (event.key === 'ArrowRight') next = providers[(index + 1) % providers.length]
                  if (event.key === 'ArrowLeft')
                    next = providers[(index - 1 + providers.length) % providers.length]
                  if (event.key === 'Home') next = providers[0]
                  if (event.key === 'End') next = providers[providers.length - 1]
                  if (next) {
                    event.preventDefault()
                    setProvider(next)
                    setFilter('')
                    document.getElementById(`model-provider-tab-${next}`)?.focus()
                  }
                }}
              >
                {providers.map((name) => (
                  <button
                    key={name}
                    id={`model-provider-tab-${name}`}
                    type="button"
                    role="tab"
                    aria-selected={name === provider}
                    aria-controls="model-provider-panel"
                    tabIndex={name === provider ? 0 : -1}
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

        <div
          id="model-provider-panel"
          role="tabpanel"
          aria-labelledby={providers.length > 1 ? `model-provider-tab-${provider}` : undefined}
          className="min-h-0 flex-1 overflow-y-auto px-5 py-4"
        >
          {phase === 'loading' && (
            <p className="flex items-center gap-2 text-sm text-slate-300" role="status">
              <Loader2 size={16} className="animate-spin" aria-hidden="true" />
              Asking {label} which models are available…
            </p>
          )}

          {phase === 'error' && (
            <div role="alert" className="rounded-xl border border-red-500/40 bg-red-500/10 px-4 py-3">
              <p className="flex items-start gap-2 text-sm text-red-100">
                <AlertTriangle size={16} className="mt-0.5 shrink-0" aria-hidden="true" />
                <span>
                  {aiErrorCopy
                    ? `${aiErrorCopy.title}. ${aiErrorCopy.message}`
                    : (error?.message ??
                      'The model list could not be loaded.')}
                </span>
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
                  {isOllama
                    ? `${label} returned no models. Pull a model first (for example ` +
                      'ollama pull llama3.2), then try again.'
                    : `${label} returned no models for this API key. Check that the key ` +
                      'belongs to a project with model access, then try again.'}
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
