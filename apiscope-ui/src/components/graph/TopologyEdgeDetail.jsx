import { Loader2, RefreshCw } from 'lucide-react'
import { Notice, SecondaryButton } from '../Notice'
import { fetchEdgeTraces } from '../../api/graphApi'
import { useGraphResource } from '../../hooks/graph/useGraphResource'
import { DetailHeading, DetailShell, OperationsTable, StatGrid, TraceSummaryList } from './DetailPanel'
import { describeGraphError } from './graphErrors'
import { formatAgo, formatClock } from './graphUtils'

/**
 * Detail panel for one topology connection: traffic stats, the
 * operations that travelled it, and recent traces (fetched from
 * /graph/edge-traces) that open the waterfall when clicked.
 */
export default function TopologyEdgeDetail({
  edge,
  sourceLabel,
  targetLabel,
  windowMinutes,
  onSelectTrace,
  selectedTraceId,
  onClose,
}) {
  const { data, loading, error, reload } = useGraphResource(
    (signal) => fetchEdgeTraces(edge.source, edge.target, windowMinutes, signal),
    `edge:${edge.source}>${edge.target}:${windowMinutes}`,
  )
  const describedError = error ? describeGraphError(error, 'load traces for this connection') : null

  return (
    <DetailShell
      title={`${sourceLabel} → ${targetLabel}`}
      subtitle={edge.kind === 'db' ? 'Database connection' : 'HTTP connection'}
      onClose={onClose}
    >
      <StatGrid stats={edge} />
      {edge.lastSeenEpochMs && (
        <p className="mt-3 text-sm text-slate-300">
          Last traffic {formatAgo(edge.lastSeenEpochMs)} ({formatClock(edge.lastSeenEpochMs)})
        </p>
      )}

      <DetailHeading>Operations on this connection</DetailHeading>
      <OperationsTable
        operations={edge.operations}
        emptyText="No operation breakdown was recorded for this connection."
      />

      <DetailHeading>Recent traces</DetailHeading>
      {loading && (
        <p className="flex items-center gap-2 text-sm text-slate-300" role="status">
          <Loader2 size={15} className="animate-spin text-violet-300" aria-hidden="true" />
          Loading recent traces…
        </p>
      )}
      {error && (
        <Notice
          tone="error"
          title={describedError.title}
          actions={
            <SecondaryButton onClick={reload}>
              <RefreshCw size={14} aria-hidden="true" /> Try again
            </SecondaryButton>
          }
        >
          <p>{describedError.message}</p>
        </Notice>
      )}
      {data && (
        <TraceSummaryList
          traces={data.traces}
          onSelectTrace={onSelectTrace}
          selectedTraceId={selectedTraceId}
          emptyText="No traces travelled this connection in the selected window."
        />
      )}
    </DetailShell>
  )
}
