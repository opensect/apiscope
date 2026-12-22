import { useEffect, useId, useState } from 'react'
import { KeyRound, ListOrdered, Loader2, RotateCcw, Save } from 'lucide-react'
import { Notice, PrimaryButton, SecondaryButton } from '../Notice'
import { providerLabel } from '../../constants/providers'
import ModelPicker from './ModelPicker'
import { aiServiceErrorCopy, describeAiService } from '../../utils/aiService'

/**
 * One LLM settings section (Chat or Embeddings): current effective
 * provider/model/key state, provider dropdown, model field with
 * fetch-and-choose from the provider's catalogue, masked API-key field
 * (never pre-filled with a stored key), Save and Clear.
 *
 * The entered key is sent only to the protected backend endpoints
 * (save / fetch models); it is cleared from the form after a save and
 * never written to browser storage.
 */
export default function LlmSideSection({
  capability,
  title,
  description,
  side,
  aiService,
  providers,
  disabled,
  runProtected,
  onSave,
  onClear,
  onFetchModels,
}) {
  const options = providers.filter(
    (provider) => capability === 'chat' || provider.supportsEmbedding,
  )
  const initialProvider =
    options.find((provider) => provider.provider === side?.provider)?.provider ??
    options[0]?.provider ??
    ''
  const [provider, setProvider] = useState(initialProvider)
  const [model, setModel] = useState(side?.model ?? '')
  const [apiKey, setApiKey] = useState('')
  const [busy, setBusy] = useState(null) // 'save' | 'clear' | 'models'
  const [feedback, setFeedback] = useState(null) // {tone, text}
  const [models, setModels] = useState(null)
  const uid = useId()

  // Re-sync the form when the effective config changes underneath us
  // (after save/clear the parent reloads it).
  useEffect(() => {
    setProvider(initialProvider)
    setModel(side?.model ?? '')
    setApiKey('')
    setModels(null)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [side?.provider, side?.model, side?.source])

  const selected = options.find((option) => option.provider === provider)
  const defaultModel =
    capability === 'embedding'
      ? selected?.defaultEmbeddingModel
      : selected?.defaultChatModel
  const keyRequired = selected?.apiKeyRequired === true
  const currentLabel = side?.provider
    ? `${providerLabel(side.provider) ?? side.provider}${side.model ? ` · ${side.model}` : ''}`
    : 'Not configured'
  const sourceLabel =
    side?.source === 'runtime'
      ? 'set from this UI (in the AI service, memory only)'
      : side?.source === 'environment'
        ? 'from the AI service environment'
        : 'not configured'

  // AI-service failures get the shared mode-aware guidance; every
  // other failure keeps the backend's own plain-English message.
  const errorText = (error, fallback) =>
    error?.kind === 'ai-service-unavailable' ||
    (error?.status === 503 && describeAiService(aiService))
      ? aiServiceErrorCopy(aiService, error?.serverMessage).message
      : (error?.serverMessage ?? error?.message ?? fallback)

  const act = async (kind, action, successText) => {
    setBusy(kind)
    setFeedback(null)
    try {
      const result = await runProtected(action)
      if (result != null) {
        setFeedback({ tone: 'success', text: result.message ?? successText })
        if (kind === 'save') setApiKey('')
      }
      return result
    } catch (error) {
      setFeedback({
        tone: 'error',
        text: errorText(
          error,
          'Something went wrong. Nothing was changed.',
        ),
      })
      return null
    } finally {
      setBusy(null)
    }
  }

  const save = () =>
    act('save', (adminToken) =>
      onSave({ provider, model, apiKey }, adminToken),
    )

  const clear = () => act('clear', (adminToken) => onClear(adminToken))

  const fetchModels = async () => {
    setBusy('models')
    setFeedback(null)
    try {
      const result = await runProtected((adminToken) =>
        onFetchModels(provider, apiKey, adminToken),
      )
      if (result != null) setModels(result.models)
    } catch (error) {
      setModels(null)
      setFeedback({
        tone: 'error',
        text: errorText(
          error,
          'Could not fetch models from the provider.',
        ),
      })
    } finally {
      setBusy(null)
    }
  }

  const inputClass =
    'w-full rounded-lg border border-line-strong bg-ink-900 px-3 py-2 text-sm text-slate-100 placeholder:text-slate-400 focus:border-violet-500/60 disabled:opacity-50'
  const labelClass =
    'mb-1 block text-xs font-semibold tracking-widest text-slate-400 uppercase'

  return (
    <section
      aria-label={`${title} settings`}
      className="rounded-2xl border border-line bg-ink-850 p-4"
    >
      <h3 className="text-sm font-semibold text-white">{title}</h3>
      <p className="mt-0.5 text-sm text-slate-400">{description}</p>
      <p className="mt-2 text-sm text-slate-300">
        Now using: <span className="font-semibold text-slate-100">{currentLabel}</span>{' '}
        <span className="text-slate-400">({sourceLabel})</span>
        {side?.apiKeyRequired && (
          <span className="text-slate-400">
            {' '}· API key {side.apiKeyConfigured ? 'set' : 'not set'}
          </span>
        )}
      </p>
      {side?.problem && (
        <p className="mt-1 text-sm text-amber-300">{side.problem}</p>
      )}

      <div className="mt-4 grid gap-3 sm:grid-cols-2">
        <div>
          <label htmlFor={`${uid}-provider`} className={labelClass}>
            Provider
          </label>
          <select
            id={`${uid}-provider`}
            value={provider}
            disabled={disabled || busy != null}
            onChange={(event) => {
              setProvider(event.target.value)
              // Never carry the previous provider's key or model over:
              // the typed key belongs to the old provider and must not
              // be sent to (or saved for) the new one, and the old
              // model name is meaningless there. Blank model = the new
              // provider's default (shown as the placeholder).
              setApiKey('')
              setModel('')
              setModels(null)
              setFeedback(null)
            }}
            className={inputClass}
          >
            {options.map((option) => (
              <option key={option.provider} value={option.provider}>
                {providerLabel(option.provider) ?? option.provider}
                {option.clientAvailable ? '' : ' (not available)'}
              </option>
            ))}
          </select>
          {selected && !selected.clientAvailable && (
            <p className="mt-1 text-xs text-amber-300">
              This provider is not available in the AI service
              {selected.dependency ? ` (${selected.dependency})` : ''}.
            </p>
          )}
        </div>
        <div>
          <label htmlFor={`${uid}-model`} className={labelClass}>
            Model
          </label>
          <input
            id={`${uid}-model`}
            type="text"
            value={model}
            disabled={disabled || busy != null}
            onChange={(event) => setModel(event.target.value)}
            placeholder={defaultModel ? `Default: ${defaultModel}` : undefined}
            autoComplete="off"
            spellCheck="false"
            className={`${inputClass} font-mono`}
          />
        </div>
      </div>

      {keyRequired && (
        <div className="mt-3">
          <label htmlFor={`${uid}-key`} className={labelClass}>
            API key
          </label>
          <input
            id={`${uid}-key`}
            type="password"
            value={apiKey}
            disabled={disabled || busy != null}
            onChange={(event) => setApiKey(event.target.value)}
            placeholder={
              side?.apiKeyConfigured && side.provider === provider
                ? 'Key already set — leave blank to keep it'
                : undefined
            }
            autoComplete="off"
            className={`${inputClass} font-mono`}
          />
          <p className="mt-1 flex items-center gap-1.5 text-xs text-slate-500">
            <KeyRound size={12} aria-hidden="true" />
            Sent through this app's backend to the AI service only — never
            stored in Java and never shown again.
            {selected?.apiKeyEnvVar && (
              <> Or set {selected.apiKeyEnvVar} in the environment.</>
            )}
          </p>
        </div>
      )}

      <div className="mt-4 flex flex-wrap items-center gap-2">
        <PrimaryButton
          onClick={save}
          disabled={disabled || busy != null || !provider}
        >
          {busy === 'save' ? (
            <Loader2 size={14} className="animate-spin" aria-hidden="true" />
          ) : (
            <Save size={14} aria-hidden="true" />
          )}
          Save {capability === 'chat' ? 'chat' : 'embedding'} settings
        </PrimaryButton>
        <SecondaryButton
          onClick={fetchModels}
          disabled={disabled || busy != null || !provider}
        >
          {busy === 'models' ? (
            <Loader2 size={14} className="animate-spin" aria-hidden="true" />
          ) : (
            <ListOrdered size={14} aria-hidden="true" />
          )}
          Fetch models
        </SecondaryButton>
        {side?.source === 'runtime' && (
          <SecondaryButton
            onClick={clear}
            disabled={disabled || busy != null}
          >
            {busy === 'clear' ? (
              <Loader2 size={14} className="animate-spin" aria-hidden="true" />
            ) : (
              <RotateCcw size={14} aria-hidden="true" />
            )}
            Clear (back to AI service configuration)
          </SecondaryButton>
        )}
      </div>

      {feedback && (
        <div className="mt-3">
          <Notice
            tone={feedback.tone}
            title={feedback.tone === 'success' ? 'Done' : 'Not saved'}
          >
            <p>{feedback.text}</p>
          </Notice>
        </div>
      )}

      {models != null &&
        (models.length === 0 ? (
          <p className="mt-3 text-sm text-slate-400">
            The provider returned no models for this key.
          </p>
        ) : (
          <ModelPicker
            models={models}
            capability={capability}
            selectedModel={model}
            onPick={(id) => setModel(id)}
          />
        ))}
    </section>
  )
}
