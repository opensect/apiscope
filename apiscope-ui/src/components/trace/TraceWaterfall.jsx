import { AlertTriangle, Server } from 'lucide-react'
import CopyButton from '../CopyButton'
import { Notice } from '../Notice'
import SpanRow from './SpanRow'
import { formatDurationMs } from '../../constants/tracing'

const TICKS = [0, 0.25, 0.5, 0.75, 1]

/**
 * Waterfall for one distributed trace: summary header (trace ID + copy,
 * total duration, span/service counts), a partial-trace notice naming
 * unreachable peers, a time axis, then one lane per service with span
 * bars positioned by start + duration. Clicking a span selects it.
 */
export default function TraceWaterfall({ trace, model, selectedSpanId, onSelectSpan }) {
  const { lanes, totalMs, spanCount, services } = model
  const missingPeers = Array.isArray(trace.missingPeers) ? trace.missingPeers : []

  return (
    <section
      aria-label="Distributed trace waterfall"
      className="overflow-hidden rounded-xl border border-line bg-ink-850"
    >
      <div className="flex flex-wrap items-center gap-x-4 gap-y-2 border-b border-line bg-ink-900 px-4 py-3">
        <p className="flex min-w-0 items-center gap-2">
          <span className="text-xs font-semibold tracking-widest text-slate-400 uppercase">
            Trace
          </span>
          <code className="truncate font-mono text-sm text-slate-100">
            {trace.traceId ?? '—'}
          </code>
          {trace.traceId && <CopyButton text={trace.traceId} label="Copy trace ID" />}
        </p>
        <p className="font-mono text-xs text-slate-400">
          {formatDurationMs(totalMs)} total · {spanCount} span
          {spanCount === 1 ? '' : 's'} · {services.length} service
          {services.length === 1 ? '' : 's'}
        </p>
      </div>

      <div className="flex flex-col gap-4 px-4 py-4">
        {trace.partial && (
          <Notice
            tone="warning"
            icon={AlertTriangle}
            title="Showing a partial trace"
          >
            <p>
              {missingPeers.length > 0 ? (
                <>
                  {missingPeers.join(', ')}{' '}
                  {missingPeers.length === 1 ? 'was' : 'were'} unreachable, so
                  spans from {missingPeers.length === 1 ? 'it' : 'them'} are
                  missing below. The bars shown are still accurate for the
                  services that answered.
                </>
              ) : (
                'Some services could not be reached, so their spans are ' +
                'missing below. The bars shown are still accurate for the ' +
                'services that answered.'
              )}
            </p>
          </Notice>
        )}

        {/* Time axis, aligned with the bar column of SpanRow's grid. */}
        <div
          aria-hidden="true"
          className="grid grid-cols-[minmax(9rem,16rem)_minmax(0,1fr)_5.5rem] gap-3 px-2"
        >
          <span className="text-xs font-semibold tracking-widest text-slate-400 uppercase">
            Operation
          </span>
          <span className="relative block h-4">
            {TICKS.map((fraction) => (
              <span
                key={fraction}
                className={`absolute font-mono text-xs text-slate-400 ${
                  fraction === 0
                    ? 'left-0'
                    : fraction === 0.25
                      ? 'left-1/4 -translate-x-1/2'
                      : fraction === 0.5
                        ? 'left-1/2 -translate-x-1/2'
                        : fraction === 0.75
                          ? 'left-3/4 -translate-x-1/2'
                          : 'right-0'
                }`}
              >
                {formatDurationMs(totalMs * fraction)}
              </span>
            ))}
          </span>
          <span className="text-right text-xs font-semibold tracking-widest text-slate-400 uppercase">
            Duration
          </span>
        </div>

        {lanes.map((lane) => (
          <div key={lane.service}>
            <h3 className="mb-1.5 flex items-center gap-2 px-2 text-sm font-semibold text-white">
              <Server size={14} className="shrink-0 text-violet-300" aria-hidden="true" />
              <span className="truncate">{lane.service}</span>
              <span className="rounded-full border border-line bg-white/5 px-2 py-0.5 font-mono text-xs text-slate-300">
                {lane.rows.length} span{lane.rows.length === 1 ? '' : 's'}
              </span>
              <span className="h-px flex-1 bg-line" aria-hidden="true" />
            </h3>
            <div className="flex flex-col">
              {lane.rows.map((row) => (
                <SpanRow
                  key={row.span.spanId ?? `${row.span.operationName}-${row.leftPct}`}
                  row={row}
                  selected={row.span.spanId != null && row.span.spanId === selectedSpanId}
                  onSelect={onSelectSpan}
                />
              ))}
            </div>
          </div>
        ))}

        <p className="px-2 text-xs text-slate-400">
          Bars run left (trace start) to right (trace end); indentation shows
          parent → child calls. Select any span to see its details. Red spans
          failed.
        </p>
      </div>
    </section>
  )
}
