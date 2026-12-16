import { useId, useState } from 'react'
import {
  AlertCircle, AlertTriangle, CheckCircle2, KeyRound, Loader2, RefreshCw,
  ShieldAlert,
} from 'lucide-react'
import { Notice, PrimaryButton, SecondaryButton } from './Notice'
import { useStatus } from '../hooks/useStatus'
import { ADMIN_TOKEN_HEADER, CONFIG_PROPERTIES } from '../constants/config'

/**
 * The reindex button + outcome, shared by AI Chat and API Explorer so both
 * behave (and explain themselves) identically. State lives in useReindex;
 * render <ReindexButton> wherever the action belongs and
 * <ReindexOutcome> where the result should be read, or use the default
 * combined control.
 */

export function ReindexButton({ reindex, label = 'Reindex endpoints' }) {
  const running = reindex.phase === 'running'
  return (
    <button
      type="button"
      onClick={reindex.run}
      disabled={running}
      title="Re-embed all scanned endpoints into the knowledge index so AI Chat uses fresh data"
      className="inline-flex items-center gap-2 rounded-lg border border-violet-500/50 bg-violet-600/10 px-3.5 py-2 text-sm font-semibold text-violet-200 transition-colors hover:bg-violet-600/25 disabled:cursor-not-allowed disabled:opacity-60"
    >
      {running ? (
        <>
          <Loader2 size={15} className="animate-spin" aria-hidden="true" />
          Reindexing…
        </>
      ) : (
        <>
          <RefreshCw size={15} aria-hidden="true" />
          {label}
        </>
      )}
    </button>
  )
}

function AdminTokenForm({ reindex }) {
  const [token, setToken] = useState('')
  const inputId = useId()

  const submit = (event) => {
    event.preventDefault()
    reindex.submitToken(token)
    setToken('')
  }

  return (
    <Notice
      tone="warning"
      icon={KeyRound}
      title={
        reindex.tokenWasRejected
          ? 'That admin token was rejected'
          : 'An admin token is required to reindex'
      }
      onDismiss={reindex.dismiss}
    >
      <p>
        Reindexing is protected: it needs a loopback caller, a logged-in
        user, or the admin token. Enter the value of{' '}
        <code className="rounded bg-ink-950 px-1.5 py-0.5 font-mono text-xs text-amber-200">
          {CONFIG_PROPERTIES.adminToken}
        </code>{' '}
        from your application configuration (application.properties / .yml). It is kept
        in memory only — cleared on page reload, never saved to browser
        storage — and sent as the{' '}
        <code className="rounded bg-ink-950 px-1.5 py-0.5 font-mono text-xs text-amber-200">
          {ADMIN_TOKEN_HEADER}
        </code>{' '}
        header.
      </p>
      <form onSubmit={submit} className="mt-3 flex flex-wrap items-center gap-2">
        <label htmlFor={inputId} className="sr-only">
          Admin token (value of the admin-token property)
        </label>
        <input
          id={inputId}
          type="password"
          autoComplete="off"
          value={token}
          onChange={(event) => setToken(event.target.value)}
          placeholder="Admin token"
          className="min-w-56 flex-1 rounded-lg border border-line-strong bg-ink-900 px-3 py-2 font-mono text-sm text-slate-100 placeholder:font-sans placeholder:text-slate-400 focus:border-amber-500/60"
        />
        <PrimaryButton type="submit" disabled={!token.trim()}>
          Save token &amp; reindex
        </PrimaryButton>
        <SecondaryButton onClick={reindex.dismiss}>Cancel</SecondaryButton>
      </form>
    </Notice>
  )
}

export function ReindexOutcome({ reindex }) {
  const { phase, message } = reindex

  if (phase === 'needs-token') return <AdminTokenForm reindex={reindex} />
  if (phase === 'idle') return null
  if (phase === 'running') {
    return (
      <Notice tone="info" icon={Loader2} title="Reindexing your endpoints…">
        <p>
          Every scanned endpoint is being embedded into the knowledge index. This can
          take a while with a local model — AI answers may be incomplete until it
          finishes. Watch the Knowledge index status above.
        </p>
      </Notice>
    )
  }
  if (phase === 'done') {
    return (
      <Notice tone="success" icon={CheckCircle2} title="Reindex complete" onDismiss={reindex.dismiss}>
        <p>{message}</p>
      </Notice>
    )
  }
  if (phase === 'already-running') {
    return (
      <Notice tone="info" title="Reindex already running" onDismiss={reindex.dismiss}>
        <p>{message}</p>
      </Notice>
    )
  }
  return (
    <Notice
      tone="error"
      icon={phase === 'unreachable' ? AlertTriangle : AlertCircle}
      title={phase === 'unreachable' ? "Couldn't start the reindex" : 'Reindex failed'}
      onDismiss={reindex.dismiss}
      actions={
        <SecondaryButton onClick={reindex.run}>
          <RefreshCw size={14} aria-hidden="true" /> Try reindex again
        </SecondaryButton>
      }
    >
      <p>{message}</p>
    </Notice>
  )
}

export default function ReindexControl({ reindex, label }) {
  return (
    <div className="flex flex-col items-start gap-3">
      <ReindexButton reindex={reindex} label={label} />
      <div className="w-full">
        <ReindexOutcome reindex={reindex} />
      </div>
    </div>
  )
}

/**
 * Visible warning only when reindex is genuinely unprotected: remote admin
 * explicitly allowed with no admin token configured. By default mutating
 * endpoints require loopback, the admin token, or a logged-in user, so no
 * warning is shown for the default protected state.
 */
export function ReindexAdminWarning() {
  const { phase, status } = useStatus()
  const unprotected =
    status?.protection != null
      ? status.protection.allowRemoteAdmin &&
        !status.protection.adminTokenConfigured
      : status != null && !status.adminTokenRequired
  if (phase !== 'ready' || !status || !unprotected) return null
  return (
    <Notice tone="warning" icon={ShieldAlert} title="Remote admin is unprotected">
      <p>
        Remote admin is allowed without a token — anyone who can reach this
        app can trigger a reindex or mock-data generation. Set{' '}
        <code className="rounded bg-ink-950 px-1.5 py-0.5 font-mono text-xs text-amber-200">
          {CONFIG_PROPERTIES.adminToken}
        </code>{' '}
        or turn off{' '}
        <code className="rounded bg-ink-950 px-1.5 py-0.5 font-mono text-xs text-amber-200">
          {CONFIG_PROPERTIES.allowRemoteAdmin}
        </code>{' '}
        in your application configuration and restart.
      </p>
    </Notice>
  )
}
