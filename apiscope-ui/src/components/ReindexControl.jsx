import {
  AlertCircle, AlertTriangle, CheckCircle2, Loader2, RefreshCw,
  ShieldAlert,
} from 'lucide-react'
import { Notice, SecondaryButton } from './Notice'
import AdminTokenPrompt from './AdminTokenPrompt'
import { useStatus } from '../hooks/useStatus'
import { CONFIG_PROPERTIES } from '../constants/config'

/**
 * The reindex button + outcome, shared by AI Chat and API Explorer so both
 * behave (and explain themselves) identically. State lives in useReindex;
 * render <ReindexButton> wherever the action belongs and
 * <ReindexOutcome> where the result should be read.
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
  return (
    <AdminTokenPrompt
      title="An admin token is required to reindex"
      actionLabel="reindex"
      rejected={reindex.tokenWasRejected}
      onSubmit={reindex.submitToken}
      onDismiss={reindex.dismiss}
    />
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
          finishes. The banner at the top of AI Chat shows the indexing
          state until it is done.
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
