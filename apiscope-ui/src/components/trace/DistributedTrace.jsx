import { useMemo, useState } from 'react'
import { AlertCircle, Network, RefreshCw, SearchX } from 'lucide-react'
import { Notice, SecondaryButton, SkeletonRows, StatePanel } from '../Notice'
import TraceSearch from './TraceSearch'
import TraceWaterfall from './TraceWaterfall'
import SpanDetail from './SpanDetail'
import { buildTraceModel } from './traceModel'
import { useTrace } from '../../hooks/useTrace'

/**
 * Distributed trace view: paste a trace ID to see the request's journey
 * across services as a waterfall. Loading, unknown-trace (404),
 * loopback-only (403), network failure, partial traces and empty traces
 * are all explained in plain English. `initialTraceId` + `nonce` load a
 * trace handed over from a completed live trace.
 */
export default function DistributedTrace({ initialTraceId, nonce }) {
  const { phase, trace, error, load, retry } = useTrace()
  const [selectedSpan, setSelectedSpan] = useState(null)

  const model = useMemo(
    () => (trace ? buildTraceModel(trace) : null),
    [trace],
  )

  const handleLoad = (traceId) => {
    setSelectedSpan(null)
    load(traceId)
  }

  return (
    <div className="flex flex-col gap-5">
      <section
        aria-label="Load a distributed trace"
        className="rounded-xl border border-line bg-ink-850 p-4"
      >
        <h2 className="flex items-center gap-2 text-base font-semibold text-white">
          <Network size={17} className="text-violet-300" aria-hidden="true" />
          Distributed trace
        </h2>
        <p className="mt-1 mb-4 text-sm leading-relaxed text-slate-300">
          See one request travel across your services: which service called
          which, how long each hop took, and where it failed. Paste a trace
          ID from a log line, a response header, or a completed live trace.
        </p>
        <TraceSearch
          onLoad={handleLoad}
          loading={phase === 'loading'}
          initialTraceId={initialTraceId}
          nonce={nonce}
        />
      </section>

      {phase === 'idle' && (
        <StatePanel icon={Network} title="No trace loaded yet">
          <p>
            Load a trace above to see its waterfall: one lane per service,
            bars sized by how long each operation took, and red bars where
            something failed.
          </p>
        </StatePanel>
      )}

      {phase === 'loading' && <SkeletonRows rows={5} label="Loading trace…" />}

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
              The trace exists but contains no recorded operations
              {trace.partial
                ? ' — and it is marked partial, so the services that hold ' +
                  'its spans could not be reached.'
                : '. It may still be in flight, or tracing may not be ' +
                  'enabled in the services it passed through.'}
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
                Select a span in the waterfall to see its service, timing and
                attributes.
              </p>
            )}
          </>
        )
      )}
    </div>
  )
}
