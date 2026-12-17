import { AlertCircle, AlertTriangle, Loader2, RefreshCw } from 'lucide-react'
import { Notice, SecondaryButton, SkeletonRows, StatePanel } from '../Notice'
import { describeGraphError } from './graphErrors'

/**
 * Shared loading / error / warning states for every graph tab, so each
 * one explains itself in plain English with a way to retry — never a
 * blank panel or a bare "HTTP 500".
 */

/** Full-panel error (nothing loaded yet) with a Retry button. */
export function GraphErrorPanel({ error, what, onRetry, resource }) {
  const described = describeGraphError(error, what, resource)
  return (
    <StatePanel
      icon={AlertCircle}
      tone="error"
      title={described.title}
      actions={
        onRetry && (
          <SecondaryButton onClick={onRetry}>
            <RefreshCw size={14} aria-hidden="true" /> Try again
          </SecondaryButton>
        )
      }
    >
      <p>{described.message}</p>
    </StatePanel>
  )
}

/** Inline error banner shown above stale-but-usable data. */
export function GraphErrorNotice({ error, what, onRetry, resource }) {
  const described = describeGraphError(error, what, resource)
  return (
    <Notice
      tone="error"
      icon={AlertCircle}
      title={`${described.title} — showing the last data that loaded`}
      actions={
        onRetry && (
          <SecondaryButton onClick={onRetry}>
            <RefreshCw size={14} aria-hidden="true" /> Try again
          </SecondaryButton>
        )
      }
    >
      <p>{described.message}</p>
    </Notice>
  )
}

/** Loading placeholder with an honest label. */
export function GraphLoading({ label }) {
  return (
    <div className="flex flex-col gap-3" role="status" aria-label={label}>
      <p className="flex items-center gap-2 text-sm text-slate-300">
        <Loader2 size={15} className="animate-spin text-violet-300" aria-hidden="true" />
        {label}
      </p>
      <SkeletonRows rows={4} label={label} />
    </div>
  )
}

/** Backend warnings + truncation notice, shown verbatim but framed. */
export function GraphWarnings({ warnings = [], truncated = false, truncatedText }) {
  if (!truncated && warnings.length === 0) return null
  return (
    <Notice tone="warning" icon={AlertTriangle} title="This graph may be incomplete">
      <ul className="list-disc space-y-1 pl-5">
        {truncated && (
          <li>
            {truncatedText ??
              'The backend truncated the result to keep it readable, so some items are not shown.'}
          </li>
        )}
        {warnings.map((warning, index) => (
          <li key={index}>{String(warning)}</li>
        ))}
      </ul>
    </Notice>
  )
}
