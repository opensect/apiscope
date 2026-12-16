import { useEffect, useMemo, useState } from 'react'
import { AlertCircle, RefreshCw, SearchX, X } from 'lucide-react'
import { Notice, SecondaryButton, SkeletonRows, StatePanel } from '../Notice'
import TraceWaterfall from '../trace/TraceWaterfall'
import SpanDetail from '../trace/SpanDetail'
import { buildTraceModel } from '../trace/traceModel'
import { useTrace } from '../../hooks/useTrace'

/**
 * Inline distributed-trace waterfall for a trace picked in the topology
 * detail panels. Reuses the Flow Tracer's trace loading + waterfall, so
 * 404 (expired), 403 (loopback-only) and network failures read the same
 * everywhere.
 */
export default function TraceViewer({ traceId, onClose }) {
  const { phase, trace, error, load, retry } = useTrace()
  const [selectedSpan, setSelectedSpan] = useState(null)

  useEffect(() => {
    setSelectedSpan(null)
    if (traceId) load(traceId)
  }, [traceId, load])

  const model = useMemo(() => (trace ? buildTraceModel(trace) : null), [trace])

  if (!traceId) return null

  return (
    <section aria-label="Trace waterfall" className="fade-in flex flex-col gap-3">
      <div className="flex flex-wrap items-center gap-2">
        <h2 className="text-sm font-semibold text-white">Trace waterfall</h2>
        <code className="truncate font-mono text-xs text-slate-400">{traceId}</code>
        <button
          type="button"
          onClick={onClose}
          className="ml-auto inline-flex items-center gap-1 rounded-lg border border-line-strong bg-ink-800 px-2.5 py-1.5 text-xs font-semibold text-slate-200 transition-colors hover:border-violet-500/50 hover:text-white"
        >
          <X size={13} aria-hidden="true" /> Close trace
        </button>
      </div>

      {phase === 'loading' && <SkeletonRows rows={4} label="Loading trace…" />}

      {phase === 'error' && error && (
        <Notice
          tone="error"
          icon={AlertCircle}
          title={error.title}
          actions={
            <SecondaryButton onClick={retry}>
              <RefreshCw size={14} aria-hidden="true" /> Try again
            </SecondaryButton>
          }
        >
          <p>{error.message}</p>
        </Notice>
      )}

      {phase === 'done' && trace && model && (
        model.spanCount === 0 ? (
          <StatePanel icon={SearchX} title="This trace has no spans">
            <p>
              The trace exists but contains no recorded operations. It may
              still be in flight, or tracing may not be enabled in the
              services it passed through.
            </p>
          </StatePanel>
        ) : (
          <>
            <TraceWaterfall
              trace={trace}
              model={model}
              selectedSpanId={selectedSpan?.spanId}
              onSelectSpan={setSelectedSpan}
            />
            {selectedSpan ? (
              <SpanDetail span={selectedSpan} onClose={() => setSelectedSpan(null)} />
            ) : (
              <p className="text-sm text-slate-400">
                Select a span in the waterfall to see its service, timing and attributes.
              </p>
            )}
          </>
        )
      )}
    </section>
  )
}
