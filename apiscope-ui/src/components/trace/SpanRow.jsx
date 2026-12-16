import { AlertTriangle } from 'lucide-react'
import { formatDurationMs, spanKind } from '../../constants/tracing'

/** Label indentation per parent depth (static classes — CSP-safe). */
const DEPTH_CLASSES = ['pl-0', 'pl-4', 'pl-8', 'pl-12', 'pl-16', 'pl-20']

/**
 * One span in the waterfall: operation label (indented by parent depth),
 * a bar positioned/sized by start + duration within the trace window, and
 * the duration. The bar is an SVG rect (attributes, not inline styles, so
 * it holds under a tight CSP). The whole row is a button — keyboard
 * selectable with Enter/Space, aria-pressed marks the selected span.
 */
export default function SpanRow({ row, selected, onSelect }) {
  const { span, depth, leftPct, widthPct, durationMs, latencyNote } = row
  const kind = spanKind(span.kind)
  const failed = span.status === 'error'
  const operation = span.operationName || '(unnamed operation)'

  return (
    <button
      type="button"
      onClick={() => onSelect(span)}
      aria-pressed={selected}
      aria-label={`${operation}, ${kind.label} span in ${span.serviceName ?? 'unknown service'}, ${formatDurationMs(durationMs)}${failed ? ', failed' : ''}. Show span details.`}
      className={`grid w-full grid-cols-[minmax(9rem,16rem)_minmax(0,1fr)_5.5rem] items-center gap-3 rounded-lg px-2 py-1.5 text-left transition-colors ${
        selected
          ? 'bg-violet-600/20 ring-1 ring-violet-500/60'
          : 'hover:bg-white/5'
      }`}
    >
      <span className={`min-w-0 ${DEPTH_CLASSES[Math.min(depth, DEPTH_CLASSES.length - 1)]}`}>
        <span className="flex items-center gap-1.5">
          {failed && (
            <AlertTriangle size={13} className="shrink-0 text-red-300" aria-hidden="true" />
          )}
          <span
            className={`truncate font-mono text-[13px] ${failed ? 'font-semibold text-red-200' : 'text-slate-100'}`}
            title={operation}
          >
            {operation}
          </span>
        </span>
        <span className={`block truncate text-xs ${kind.textClass}`}>
          {kind.label}
          {latencyNote ? <span className="text-slate-400"> · {latencyNote}</span> : null}
        </span>
      </span>

      <svg
        viewBox="0 0 1000 18"
        preserveAspectRatio="none"
        className="h-[18px] w-full"
        aria-hidden="true"
      >
        <rect x="0" y="7" width="1000" height="4" className="fill-white/5" />
        <rect
          x={leftPct * 10}
          y="3"
          width={Math.max(widthPct * 10, 4)}
          height="12"
          rx="3"
          className={failed ? 'fill-red-500' : kind.barClass}
        />
      </svg>

      <span
        className={`text-right font-mono text-[13px] ${failed ? 'font-semibold text-red-200' : 'text-slate-300'}`}
      >
        {formatDurationMs(durationMs)}
      </span>
    </button>
  )
}
