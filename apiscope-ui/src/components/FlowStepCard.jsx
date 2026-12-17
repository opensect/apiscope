import { useId, useState } from 'react'
import { AlertTriangle, ChevronDown, ChevronUp, Database, Flame } from 'lucide-react'
import CopyButton from './CopyButton'

const LAYER_STYLES = {
  CONTROLLER: 'border-violet-500/40 bg-violet-500/15 text-violet-200',
  SERVICE: 'border-blue-500/40 bg-blue-500/15 text-blue-200',
  REPOSITORY: 'border-amber-500/40 bg-amber-500/15 text-amber-200',
  COMPONENT: 'border-line-strong bg-white/5 text-slate-200',
}

const HOT_MS = 200
const WARN_MS = 100
const FAST_MS = 30

function prettyJson(value) {
  try {
    const parsed = typeof value === 'string' ? JSON.parse(value) : value
    return JSON.stringify(parsed, null, 2)
  } catch {
    return String(value)
  }
}

function JsonPanel({ label, value, accentClass }) {
  if (!value || value === 'null') return null
  const pretty = prettyJson(value)
  return (
    <div className="mt-3">
      <p className={`mb-1.5 text-xs font-semibold tracking-widest uppercase ${accentClass}`}>
        {label}
      </p>
      <div className="overflow-hidden rounded-lg border border-line">
        <div className="flex items-center justify-between border-b border-line bg-ink-950 px-3 py-1">
          <span className="font-mono text-xs text-slate-400">json</span>
          <CopyButton text={pretty} />
        </div>
        <pre className="scrollbar-thin max-h-64 overflow-auto bg-ink-950 px-3 py-2.5 font-mono text-[13px] leading-relaxed whitespace-pre-wrap text-slate-200">
          {pretty}
        </pre>
      </div>
    </div>
  )
}

/**
 * One traced method call: layer, class.method(), duration, and — expanded —
 * its input/output JSON, any SQL it ran, and its error if it threw.
 * Slow methods (>= 200ms) are flagged as bottlenecks in words, not just
 * colour.
 */
export default function FlowStepCard({ step, isLast, defaultExpanded = false }) {
  // Collapsed by default: expanded JSON for every step is a huge DOM and
  // exposes captured payloads unasked. First/error steps start open.
  const [expanded, setExpanded] = useState(
    () => defaultExpanded || step.status === 'ERROR',
  )
  const detailId = useId()

  const isError = step.status === 'ERROR'
  const isHot = step.durationMs >= HOT_MS
  const layerClass = LAYER_STYLES[step.layer] ?? LAYER_STYLES.COMPONENT
  const durationClass =
    step.durationMs < FAST_MS
      ? 'text-emerald-300'
      : step.durationMs < WARN_MS
        ? 'text-amber-300'
        : step.durationMs < HOT_MS
          ? 'text-orange-300'
          : 'text-red-300'
  const sqlQueries = step.sqlQueries ?? []

  return (
    <div className="flex w-full flex-col items-center">
      <div
        className={`fade-in w-full overflow-hidden rounded-xl border ${
          isError
            ? 'border-red-500/50 bg-red-500/5'
            : isHot
              ? 'border-orange-500/50 bg-orange-500/5'
              : 'border-line bg-ink-850'
        }`}
      >
        <button
          type="button"
          onClick={() => setExpanded((value) => !value)}
          aria-expanded={expanded}
          aria-controls={detailId}
          className="flex w-full flex-wrap items-center gap-x-3 gap-y-2 px-4 py-3 text-left"
        >
          <span
            className={`flex h-7 w-7 shrink-0 items-center justify-center rounded-full border text-xs font-bold ${
              isError
                ? 'border-red-500/50 bg-red-500/15 text-red-200'
                : isHot
                  ? 'border-orange-500/50 bg-orange-500/15 text-orange-200'
                  : 'border-violet-500/50 bg-violet-500/15 text-violet-200'
            }`}
            aria-label={`Step ${step.stepIndex + 1}`}
          >
            {step.stepIndex + 1}
          </span>

          <span
            className={`shrink-0 rounded-md border px-2 py-0.5 text-xs font-bold tracking-wide uppercase ${layerClass}`}
          >
            {step.layer}
          </span>

          <code className="min-w-0 flex-1 font-mono text-sm break-all text-slate-100">
            {step.className}
            <span className="text-slate-400">.</span>
            {step.methodName}
            <span className="text-slate-400">()</span>
          </code>

          {sqlQueries.length > 0 && (
            <span
              title={`${sqlQueries.length} SQL ${sqlQueries.length === 1 ? 'query' : 'queries'} ran in this step`}
              className="inline-flex shrink-0 items-center gap-1.5 rounded-md border border-amber-500/40 bg-amber-500/10 px-2 py-0.5 text-xs font-semibold text-amber-200"
            >
              <Database size={12} aria-hidden="true" />
              {sqlQueries.length} SQL
            </span>
          )}

          <span
            className={`inline-flex shrink-0 items-center gap-1 font-mono text-xs font-semibold ${durationClass}`}
            title={`This method took ${step.durationMs} milliseconds`}
          >
            {isHot && <Flame size={13} className="text-orange-300" aria-hidden="true" />}
            {step.durationMs}ms
          </span>

          {isError && (
            <span className="inline-flex shrink-0 items-center gap-1 text-xs font-semibold text-red-300">
              <AlertTriangle size={14} aria-hidden="true" /> Error
            </span>
          )}

          <span className="shrink-0 text-slate-400" aria-hidden="true">
            {expanded ? <ChevronUp size={16} /> : <ChevronDown size={16} />}
          </span>
        </button>

        {isHot && !isError && (
          <p className="flex items-center gap-2 border-t border-orange-500/25 bg-orange-500/10 px-4 py-2 text-sm text-orange-200">
            <Flame size={14} className="shrink-0" aria-hidden="true" />
            Performance bottleneck — {step.durationMs}ms is over the {HOT_MS}ms threshold.
          </p>
        )}

        {expanded && (
          <div id={detailId} className="border-t border-line px-4 pb-4">
            {isError ? (
              <div className="mt-3">
                <p className="mb-1.5 text-xs font-semibold tracking-widest text-red-300 uppercase">
                  Error thrown by this method
                </p>
                <pre className="scrollbar-thin max-h-72 overflow-auto rounded-lg border border-red-500/30 bg-ink-950 px-3 py-2.5 font-mono text-[13px] leading-relaxed whitespace-pre-wrap text-red-200">
                  {step.errorMessage || '(no error message was captured)'}
                </pre>
              </div>
            ) : (
              <>
                <JsonPanel label="Input" value={step.inputJson} accentClass="text-sky-300" />
                <JsonPanel label="Output" value={step.outputJson} accentClass="text-emerald-300" />
                {!step.inputJson && !step.outputJson && sqlQueries.length === 0 && (
                  <p className="mt-3 text-sm text-slate-400">
                    No input, output or SQL was captured for this step.
                  </p>
                )}
              </>
            )}

            {sqlQueries.length > 0 && (
              <div className="mt-3">
                <p className="mb-1.5 flex items-center gap-2 text-xs font-semibold tracking-widest text-amber-300 uppercase">
                  <Database size={13} aria-hidden="true" />
                  SQL queries ({sqlQueries.length})
                </p>
                <div className="flex flex-col gap-2">
                  {sqlQueries.map((sql, index) => (
                    <div key={index} className="overflow-hidden rounded-lg border border-amber-500/25">
                      <div className="flex items-center justify-between border-b border-line bg-ink-950 px-3 py-1">
                        <span className="font-mono text-xs text-slate-400">query {index + 1}</span>
                        <CopyButton text={sql} />
                      </div>
                      <pre className="scrollbar-thin overflow-x-auto bg-ink-950 px-3 py-2.5 font-mono text-[13px] leading-relaxed whitespace-pre-wrap text-amber-100">
                        {sql}
                      </pre>
                    </div>
                  ))}
                </div>
              </div>
            )}
          </div>
        )}
      </div>

      {!isLast && (
        <div className="flex flex-col items-center py-1" aria-hidden="true">
          <span className="h-4 w-px border-l-2 border-dashed border-line-strong" />
          <span className="h-1.5 w-1.5 rounded-full bg-slate-500" />
          <span className="h-4 w-px border-l-2 border-dashed border-line-strong" />
        </div>
      )}
    </div>
  )
}
