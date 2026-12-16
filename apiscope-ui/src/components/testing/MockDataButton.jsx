import { AlertCircle, CheckCircle2, Info, Loader2, RefreshCw, Sparkles } from 'lucide-react'
import { Notice, SecondaryButton } from '../Notice'

/**
 * "Generate mock data" / "Regenerate" button plus its outcome. Mock data
 * comes from the LLM only (the provider is named on success); every click
 * is a fresh backend call, errors fill nothing and keep the user's typed
 * values, and generating never sends.
 */
export default function MockDataButton({ mock, onGenerate, disabledReason, hint }) {
  const loading = mock.phase === 'loading'
  const generated = mock.phase === 'done'
  const disabled = loading || Boolean(disabledReason)

  return (
    <div className="flex flex-col gap-3">
      <div className="flex flex-wrap items-center gap-3">
        <button
          type="button"
          onClick={onGenerate}
          disabled={disabled}
          title="Ask the LLM for realistic mock values based on what this endpoint takes as input"
          className="inline-flex items-center gap-2 rounded-lg border border-violet-500/50 bg-violet-600/15 px-4 py-2.5 text-sm font-semibold text-violet-100 transition-colors hover:bg-violet-600/30 disabled:cursor-not-allowed disabled:opacity-50"
        >
          {loading ? (
            <>
              <Loader2 size={15} className="animate-spin" aria-hidden="true" />
              Generating mock data…
            </>
          ) : generated ? (
            <>
              <RefreshCw size={15} aria-hidden="true" />
              Regenerate
            </>
          ) : (
            <>
              <Sparkles size={15} aria-hidden="true" />
              Generate mock data
            </>
          )}
        </button>
        <p className="text-sm text-slate-400">
          {disabledReason ??
            hint ??
            (generated
              ? 'Asks the LLM again for fresh values and refills the fields. Nothing is sent.'
              : 'The LLM fills every field with realistic values for this endpoint. Nothing is sent.')}
        </p>
      </div>

      {loading && (
        <p role="status" className="text-sm text-slate-300">
          Asking the backend to invent input values for this endpoint — this can
          take a few seconds with a local model.
        </p>
      )}

      {mock.notice && mock.phase === 'done' && (
        <Notice
          tone={mock.notice.tone}
          icon={mock.notice.tone === 'success' ? CheckCircle2 : Info}
          title={mock.notice.title}
        >
          <p>{mock.notice.message}</p>
        </Notice>
      )}

      {mock.notice && mock.phase === 'error' && (
        <Notice
          tone="error"
          icon={AlertCircle}
          title={mock.notice.title}
          actions={
            mock.notice.retry === false ? undefined : (
              <SecondaryButton onClick={onGenerate} disabled={Boolean(disabledReason)}>
                <RefreshCw size={14} aria-hidden="true" /> Retry
              </SecondaryButton>
            )
          }
        >
          <p>{mock.notice.message}</p>
        </Notice>
      )}
    </div>
  )
}
