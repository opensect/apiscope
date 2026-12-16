import { AlertCircle, AlertTriangle, CheckCircle2, Loader2, RefreshCw, XCircle } from 'lucide-react'
import CopyButton from '../CopyButton'
import { Notice, SecondaryButton } from '../Notice'
import { httpStatusLabel } from '../../utils/errors'
import { describeTargetStatus } from './testingErrors'

function prettyBody(body) {
  if (body == null || body === '') return ''
  if (typeof body !== 'string') return JSON.stringify(body, null, 2)
  try {
    return JSON.stringify(JSON.parse(body), null, 2)
  } catch {
    return body
  }
}

function statusTone(status) {
  if (status >= 200 && status < 300) return 'border-emerald-500/40 bg-emerald-500/10 text-emerald-200'
  if (status >= 300 && status < 400) return 'border-sky-500/40 bg-sky-500/10 text-sky-200'
  if (status >= 400 && status < 500) return 'border-amber-500/40 bg-amber-500/10 text-amber-200'
  return 'border-red-500/40 bg-red-500/10 text-red-200'
}

/**
 * The target endpoint's response: status with its plain-English meaning,
 * duration, headers, and the body (pretty-printed when JSON) with copy.
 * A target 4xx/5xx is explained, never hidden. Test-level failures
 * (403/400/502/network) arrive via `error` with a retry.
 */
export default function ResponseViewer({ execution, onRetry, retryDisabled }) {
  const { phase, response, error } = execution

  if (phase === 'idle') return null

  if (phase === 'running') {
    return (
      <p role="status" className="flex items-center gap-2 text-sm text-slate-300">
        <Loader2 size={15} className="animate-spin text-violet-300" aria-hidden="true" />
        Sending the request to your endpoint…
      </p>
    )
  }

  if (phase === 'error' && error) {
    return (
      <Notice
        tone="error"
        icon={AlertCircle}
        title={error.title}
        actions={
          <SecondaryButton onClick={onRetry} disabled={retryDisabled}>
            <RefreshCw size={14} aria-hidden="true" /> Send again
          </SecondaryButton>
        }
      >
        <p>{error.message}</p>
      </Notice>
    )
  }

  if (!response) return null

  const body = prettyBody(response.body)
  const headerEntries = Object.entries(response.headers ?? {})
  const ok = response.status >= 200 && response.status < 300

  return (
    <section
      aria-label="Response"
      className="overflow-hidden rounded-xl border border-line bg-ink-850"
    >
      <div className="border-b border-line bg-ink-900 px-4 py-3">
        <div className="flex flex-wrap items-center gap-3">
          <span
            className={`inline-flex items-center gap-1.5 rounded-lg border px-2.5 py-1 text-sm font-bold ${statusTone(response.status)}`}
          >
            {ok ? (
              <CheckCircle2 size={15} aria-hidden="true" />
            ) : (
              <XCircle size={15} aria-hidden="true" />
            )}
            {httpStatusLabel(response.status)}
          </span>
          {response.durationMs != null && (
            <span className="font-mono text-xs text-slate-400">
              {Math.round(response.durationMs)}ms
            </span>
          )}
          <span className="ml-auto">
            <CopyButton text={body} label="Copy body" />
          </span>
        </div>
        <p className="mt-2 text-sm text-slate-300">{describeTargetStatus(response.status)}</p>
        {response.truncated && (
          <p role="status" className="mt-2 flex items-start gap-2 text-sm font-medium text-amber-200">
            <AlertTriangle size={15} className="mt-0.5 shrink-0" aria-hidden="true" />
            The response body was truncated by the backend because it is very
            large — what you see below is only the beginning.
          </p>
        )}
      </div>

      {headerEntries.length > 0 && (
        <div className="border-b border-line px-4 py-3">
          <h3 className="text-xs font-semibold tracking-widest text-slate-300 uppercase">
            Response headers ({headerEntries.length})
          </h3>
          <dl className="scrollbar-thin mt-2 max-h-48 overflow-y-auto">
            {headerEntries.map(([name, value]) => (
              <div
                key={name}
                className="flex flex-wrap gap-x-3 border-b border-line py-1.5 last:border-b-0"
              >
                <dt className="min-w-40 font-mono text-[13px] font-semibold break-all text-slate-200">
                  {name}
                </dt>
                <dd className="min-w-0 flex-1 font-mono text-[13px] break-all text-slate-300">
                  {Array.isArray(value) ? value.join(', ') : String(value)}
                </dd>
              </div>
            ))}
          </dl>
        </div>
      )}

      <div className="px-4 py-3">
        <h3 className="text-xs font-semibold tracking-widest text-slate-300 uppercase">
          Response body
        </h3>
        <pre className="scrollbar-thin mt-2 max-h-[55vh] overflow-auto rounded-lg bg-ink-950 px-3 py-2.5 font-mono text-[13px] leading-relaxed whitespace-pre-wrap text-slate-200">
          {body || '(empty response body)'}
        </pre>
      </div>
    </section>
  )
}
