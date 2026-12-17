import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react'
import { Loader2, Settings, X } from 'lucide-react'
import AdminTokenPrompt from '../AdminTokenPrompt'
import { Notice, SecondaryButton } from '../Notice'
import { useTokens } from '../../hooks/useTokens'
import { useStatus } from '../../hooks/useStatus'
import {
  applyLlmConfig,
  clearLlmConfig,
  fetchLlmConfig,
  fetchModelsWithKey,
} from '../../api/llmSettingsApi'
import LlmSideSection from './LlmSideSection'
import UsageSection from './UsageSection'

/**
 * LLM settings dialog (gear icon): configure chat and embedding
 * provider/model/API key from the frontend, fetch-and-choose models,
 * and see usage counters.
 *
 * Runtime configuration is held in backend memory only — restarting
 * the app reverts to apiscope.llm.* properties — and the copy says so.
 * Mutating actions are protected by default; a 403 opens the shared
 * admin-token prompt and retries the pending action once.
 */
export default function LlmSettingsDialog({ onClose }) {
  const { adminToken, setAdminToken } = useTokens()
  const { refresh: refreshStatus } = useStatus()
  const [config, setConfig] = useState(null)
  const [loadError, setLoadError] = useState(null)
  const [pendingAction, setPendingAction] = useState(null)
  const closeRef = useRef(null)
  const dialogRef = useRef(null)
  const onCloseRef = useRef(onClose)
  useLayoutEffect(() => {
    onCloseRef.current = onClose
  })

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

  // Focus once on mount, trap Tab inside, restore focus on unmount.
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
        'button, input, select, [href], [tabindex]:not([tabindex="-1"])',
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

  /**
   * Runs a protected action with the in-memory admin token. On 403 the
   * shared token prompt opens and the action is retried after entry;
   * the promise resolves to the action result, or null when the user
   * still has to enter the token (the retry reports its own outcome
   * through the same promise chain via pendingAction.resolve).
   */
  const runProtected = useCallback(
    (action) =>
      new Promise((resolve, reject) => {
        action(adminToken).then(resolve, (error) => {
          if (error?.status === 403) {
            setPendingAction({ action, resolve, reject, rejected: Boolean(adminToken) })
          } else {
            reject(error)
          }
        })
      }),
    [adminToken],
  )

  const submitAdminToken = (token) => {
    setAdminToken(token)
    const pending = pendingAction
    setPendingAction(null)
    if (!pending) return
    pending.action(token).then(pending.resolve, (error) => {
      if (error?.status === 403) {
        setPendingAction({ ...pending, rejected: true })
      } else {
        pending.reject(error)
      }
    })
  }

  const dismissAdminToken = () => {
    const pending = pendingAction
    setPendingAction(null)
    pending?.reject(
      Object.assign(
        new Error(
          'This action is protected and no admin token was entered. ' +
            'Nothing was changed.',
        ),
        { status: 403 },
      ),
    )
  }

  const afterChange = async (result) => {
    await load()
    refreshStatus()
    return result
  }

  const disabled = config != null && !config.runtimeConfigEnabled

  return (
    <div
      className="fixed inset-0 z-50 flex items-start justify-center bg-black/60 p-4 sm:items-center"
      onClick={onClose}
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
              from here. Settings apply immediately, are kept in backend
              memory only, and revert to application properties on restart.
              Use HTTPS when this UI is reachable beyond your own machine.
            </p>
          </div>
          <button
            ref={closeRef}
            type="button"
            onClick={onClose}
            aria-label="Close LLM settings"
            className="shrink-0 rounded-lg p-1.5 text-slate-300 transition-colors hover:bg-white/10 hover:text-white"
          >
            <X size={18} aria-hidden="true" />
          </button>
        </div>

        <div className="scrollbar-thin min-h-0 flex-1 space-y-4 overflow-y-auto px-5 py-4">
          {pendingAction && (
            <AdminTokenPrompt
              title="Admin token needed for LLM settings"
              actionLabel="continue"
              rejected={pendingAction.rejected}
              onSubmit={submitAdminToken}
              onDismiss={dismissAdminToken}
            />
          )}

          {config == null && !loadError && (
            <p className="flex items-center gap-2 text-sm text-slate-300" role="status">
              <Loader2 size={15} className="animate-spin text-violet-300" aria-hidden="true" />
              Loading LLM settings…
            </p>
          )}

          {loadError && (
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
                This app set{' '}
                <code className="font-mono text-xs">
                  apiscope.llm.runtime-config-enabled=false
                </code>
                , so provider, model, and keys can only be changed via
                application properties and a restart. Usage counters below
                still work.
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

          <UsageSection runProtected={runProtected} />
        </div>
      </div>
    </div>
  )
}
