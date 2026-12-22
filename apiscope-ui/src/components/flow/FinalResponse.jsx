import { CheckCircle2, Network, XCircle } from 'lucide-react'
import CopyButton from '../CopyButton'
import { SecondaryButton } from '../Notice'
import { httpStatusLabel } from '../../utils/errors'

/** Final HTTP response of a finished trace (body capped upstream). */
export default function FinalResponse({
  finalResponse, lastTraceId, onViewDistributedTrace,
}) {
  const viewDistributedTrace = onViewDistributedTrace

  return (
    <section
      aria-label="Final response"
      className="overflow-hidden rounded-xl border border-line bg-ink-850"
    >
      <div className="flex flex-wrap items-center gap-3 border-b border-line bg-ink-900 px-4 py-3">
        <span
          className={`inline-flex items-center gap-1.5 rounded-lg border px-2.5 py-1 text-sm font-bold ${
            finalResponse.ok
              ? 'border-emerald-500/40 bg-emerald-500/10 text-emerald-200'
              : 'border-red-500/40 bg-red-500/10 text-red-200'
          }`}
        >
          {finalResponse.ok ? (
            <CheckCircle2 size={15} aria-hidden="true" />
          ) : (
            <XCircle size={15} aria-hidden="true" />
          )}
          HTTP {httpStatusLabel(finalResponse.httpStatus)}
        </span>
        <span className="font-mono text-xs text-slate-400">
          {finalResponse.totalMs}ms total · {finalResponse.stepCount} method
          {finalResponse.stepCount === 1 ? '' : 's'} traced
        </span>
        {!finalResponse.ok && (
          <span className="text-sm text-slate-300">
            The endpoint answered with an error status — body below.
          </span>
        )}
        <span className="ml-auto inline-flex flex-wrap items-center gap-2">
          {lastTraceId && (
            <SecondaryButton onClick={viewDistributedTrace}>
              <Network size={14} aria-hidden="true" />
              View distributed trace
            </SecondaryButton>
          )}
          <CopyButton text={finalResponse.responseBody ?? ''} label="Copy response" />
        </span>
      </div>
      <pre className="scrollbar-thin max-h-[60vh] overflow-auto bg-ink-950 px-4 py-3 font-mono text-[13px] leading-relaxed whitespace-pre-wrap text-slate-200">
        {finalResponse.responseBody || '(empty response body)'}
      </pre>
    </section>
  )
}
