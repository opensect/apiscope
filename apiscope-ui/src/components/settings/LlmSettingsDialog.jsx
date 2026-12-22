import { useCallback, useEffect, useRef, useState } from 'react'
import { Loader2, Settings, X } from 'lucide-react'
import AdminTokenPrompt from '../AdminTokenPrompt'
import { Notice, SecondaryButton } from '../Notice'
import { useTokens } from '../../hooks/useTokens'
import { useDialogFocusTrap } from '../../hooks/useDialogFocusTrap'
import { useStatus } from '../../hooks/useStatus'
import {
  applyLlmConfig,
  clearLlmConfig,
  fetchLlmConfig,
  fetchModelsWithKey,
} from '../../api/llmSettingsApi'
import LlmSideSection from './LlmSideSection'
import UsageSection from './UsageSection'
import { describeAiService } from '../../utils/aiService'

/**
 * LLM settings dialog (gear icon): configure chat and embedding
 * provider/model/API key from the frontend, fetch-and-choose models,
 * and see usage counters.
 *
 * Configuration lives in the AI service (applied through this dialog
 * or its own configuration); this Java app stores no provider settings
 * or keys — and the copy says so.
 * Mutating actions are protected by default; a 403 opens the shared
 * admin-token prompt and retries the pending action once.
 */
export default function LlmSettingsDialog({ onClose }) {
  const { adminToken, setAdminToken } = useTokens()
  const { phase, status, refresh: refreshStatus } = useStatus()
  const aiNotice =
    phase === 'ready' ? describeAiService(status?.aiService) : null
  const [config, setConfig] = useState(null)
  const [loadError, setLoadError] = useState(null)
  // { rejected } while the head of the protected-action queue waits
  // for an admin token; busy while an action attempt is in flight.
  const [pendingAction, setPendingAction] = useState(null)
  const [busy, setBusy] = useState(false)
  const closeRef = useRef(null)
  const dialogRef = useRef(null)
  const adminTokenRef = useRef(adminToken)
  useEffect(() => {
    adminTokenRef.current = adminToken
  }, [adminToken])

  const load = useCallback(async () => {
    try {
      setConfig(await fetchLlmConfig())
      setLoadError(null)
    } catch (error) {
      setLoadError(
        error?.serverMessage ??
          error?.message ??
          'Could not load the LLM settings.',
      )
    }
  }, [])

  useEffect(() => {
    load()
  }, [load])

  /**
   * Protected actions are serialized through a queue. Each call
   * returns a promise that always settles: actions run one at a time
   * (chat save, embedding save, fetch-models and usage reset can be
   * clicked concurrently), and when the head action answers 403 the
   * shared admin-token prompt opens for it while later actions wait
   * behind it — they then run with the entered token instead of
   * overwriting the pending prompt and orphaning the first promise.
   */
  const queueRef = useRef([])
  const processingRef = useRef(false)

  const noTokenError = () =>
    Object.assign(
      new Error(
        'This action is protected and no admin token was entered. ' +
          'Nothing was changed.',
      ),
      { status: 403 },
    )

  const pumpQueue = useCallback(() => {
    if (processingRef.current) return
    const head = queueRef.current[0]
    if (!head) return
    processingRef.current = true
    setBusy(true)
    const token = adminTokenRef.current
    // Promise.resolve().then(...) also turns a synchronous throw
    // from the action into a rejection, so the queue never stalls.
    Promise.resolve()
      .then(() => head.action(token))
      .then(
      (result) => {
        queueRef.current.shift()
        processingRef.current = false
        setBusy(false)
        head.resolve(result)
        pumpQueue()
      },
      (error) => {
        processingRef.current = false
        setBusy(false)
        if (error?.status === 403) {
          // Head stays queued; the prompt retries it (submitAdminToken)
          // or cancels it (dismissAdminToken). Later actions wait.
          setPendingAction({ rejected: Boolean(token) })
        } else {
          queueRef.current.shift()
          head.reject(error)
          pumpQueue()
        }
      },
    )
  }, [])

  const runProtected = useCallback(
    (action) =>
      new Promise((resolve, reject) => {
        queueRef.current.push({ action, resolve, reject })
        pumpQueue()
      }),
    [pumpQueue],
  )

  const submitAdminToken = (token) => {
    setAdminToken(token)
    adminTokenRef.current = token
    setPendingAction(null)
    pumpQueue()
  }

  const dismissAdminToken = () => {
    setPendingAction(null)
    const head = queueRef.current.shift()
    head?.reject(noTokenError())
    pumpQueue()
  }

  /**
   * Close rules: while an action attempt is in flight the dialog
   * stays open (closing would hide whether the save applied — the
   * request itself cannot be cancelled from here). While the token
   * prompt is waiting, closing cancels every queued action with the
   * same plain-English rejection, so no promise is left unsettled
   * and nothing is changed.
   */
  const requestClose = useCallback(() => {
    if (processingRef.current) return
    if (queueRef.current.length > 0) {
      const queued = queueRef.current
      queueRef.current = []
      setPendingAction(null)
      queued.forEach((entry) => entry.reject(noTokenError()))
    }
    onClose()
  }, [onClose])

  useDialogFocusTrap({
    dialogRef,
    initialFocusRef: closeRef,
    onEscape: requestClose,
  })

  const afterChange = async (result) => {
    await load()
    refreshStatus()
    return result
  }

  const disabled = config != null && !config.runtimeConfigEnabled

  return (
    <div
      className="fixed inset-0 z-50 flex items-start justify-center bg-black/60 p-4 sm:items-center"
      onClick={requestClose}
    >
      <div
        ref={dialogRef}
        role="dialog"
        aria-modal="true"
        aria-label="LLM settings"
        className="flex max-h-[92vh] w-full max-w-3xl flex-col rounded-2xl border border-line-strong bg-ink-900 shadow-2xl"
        onClick={(event) => event.stopPropagation()}
      >
        <div className="flex items-start gap-3 border-b border-line px-5 py-4">
          <span
            className="flex h-9 w-9 shrink-0 items-center justify-center rounded-lg bg-violet-600/20 text-violet-300"
            aria-hidden="true"
          >
            <Settings size={17} />
          </span>
          <div className="min-w-0 flex-1">
            <h2 className="text-base font-semibold text-slate-100">
              LLM settings
            </h2>
            <p className="mt-0.5 text-sm text-slate-400">
              Configure the chat and embedding provider, model, and API key
              from here. Settings apply immediately in the AI service;
              this app stores no keys. Use HTTPS when this UI is
              reachable beyond your own machine.
            </p>
          </div>
          <button
            ref={closeRef}
            type="button"
            onClick={requestClose}
            disabled={busy}
            aria-label="Close LLM settings"
            title={
              busy
                ? 'Wait for the current action to finish before closing'
                : undefined
            }
            className="shrink-0 rounded-lg p-1.5 text-slate-300 transition-colors hover:bg-white/10 hover:text-white disabled:cursor-not-allowed disabled:opacity-40"
          >
            <X size={18} aria-hidden="true" />
          </button>
        </div>

        <div className="scrollbar-thin min-h-0 flex-1 space-y-4 overflow-y-auto px-5 py-4">
          {busy && (
            <p className="flex items-center gap-2 text-sm text-slate-300" role="status">
              <Loader2 size={15} className="animate-spin text-violet-300" aria-hidden="true" />
              Working… this dialog stays open until the current action
              finishes, so you can see whether it was applied.
            </p>
          )}
          {pendingAction && (
            <AdminTokenPrompt
              title="Admin token needed for LLM settings"
              actionLabel="continue"
              rejected={pendingAction.rejected}
              onSubmit={submitAdminToken}
              onDismiss={dismissAdminToken}
            />
          )}

          {aiNotice && (
            <Notice
              tone={aiNotice.tone}
              title={aiNotice.title}
              actions={
                <SecondaryButton
                  onClick={() => {
                    load()
                    refreshStatus()
                  }}
                >
                  Try again
                </SecondaryButton>
              }
            >
              <p>
                {aiNotice.message} LLM settings and usage counters need
                the AI service
                {aiNotice.kind === 'starting'
                  ? ', so they will be available once it is ready.'
                  : '.'}
              </p>
            </Notice>
          )}

          {config == null && !loadError && !aiNotice && (
            <p className="flex items-center gap-2 text-sm text-slate-300" role="status">
              <Loader2 size={15} className="animate-spin text-violet-300" aria-hidden="true" />
              Loading LLM settings…
            </p>
          )}

          {loadError && !aiNotice && (
            <Notice
              tone="error"
              title="Could not load LLM settings"
              actions={
                <SecondaryButton onClick={load}>Try again</SecondaryButton>
              }
            >
              <p>{loadError}</p>
            </Notice>
          )}

          {disabled && (
            <Notice tone="warning" title="Runtime LLM configuration is disabled">
              <p>
                The AI service reports runtime configuration as disabled,
                so provider, model, and keys can only be changed in the
                AI service configuration. Usage counters below still work.
              </p>
            </Notice>
          )}

          {config && (
            <>
              <LlmSideSection
                capability="chat"
                title="Chat"
                description="Answers questions and generates mock data."
                side={config.chat}
                aiService={status?.aiService}
                providers={config.providers}
                disabled={disabled}
                runProtected={runProtected}
                onSave={(payload, token) =>
                  applyLlmConfig('chat', payload, token).then(afterChange)
                }
                onClear={(token) =>
                  clearLlmConfig('chat', token).then(afterChange)
                }
                onFetchModels={(provider, apiKey, token) =>
                  fetchModelsWithKey(provider, apiKey, token)
                }
              />
              <LlmSideSection
                capability="embedding"
                title="Embeddings"
                description="Indexes your endpoints for AI Chat search. Saving triggers a reindex."
                side={config.embedding}
                aiService={status?.aiService}
                providers={config.providers}
                disabled={disabled}
                runProtected={runProtected}
                onSave={(payload, token) =>
                  applyLlmConfig('embedding', payload, token).then(afterChange)
                }
                onClear={(token) =>
                  clearLlmConfig('embedding', token).then(afterChange)
                }
                onFetchModels={(provider, apiKey, token) =>
                  fetchModelsWithKey(provider, apiKey, token)
                }
              />
            </>
          )}

          <UsageSection runProtected={runProtected} unavailableSummary={aiNotice?.summary} />
        </div>
      </div>
    </div>
  )
}
