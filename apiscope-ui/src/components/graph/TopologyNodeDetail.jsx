import { ChevronDown, ChevronUp, Loader2, RefreshCw } from 'lucide-react'
import { Notice, SecondaryButton } from '../Notice'
import { fetchGraphNode } from '../../api/graphApi'
import { useGraphResource } from '../../hooks/graph/useGraphResource'
import { DetailHeading, DetailShell, OperationsTable, StatGrid, TraceSummaryList } from './DetailPanel'
import { describeGraphError } from './graphErrors'
import { formatAgo, formatClock } from './graphUtils'

const KIND_LABELS = {
  service: 'Service',
  database: 'Database',
  external: 'External system',
}

/**
 * Detail panel for one topology node. Stats come from the topology
 * payload immediately; operations + recent traces are fetched from
 * /graph/node. Status-peer state and the scanned endpoint count are
 * merged in by the parent. Expanding a service shows its endpoints as
 * sub-nodes on the canvas.
 */
export default function TopologyNodeDetail({
  node,
  windowMinutes,
  peer,
  endpointCount,
  expanded,
  onToggleExpand,
  onSelectTrace,
  selectedTraceId,
  onClose,
}) {
  const fetchable = node.kind === 'service' || node.kind === 'external'
  const { data, loading, refreshing, error, loadedAt, reload } = useGraphResource(
    (signal) => fetchGraphNode(node.id, windowMinutes, signal),
    fetchable ? `node:${node.id}:${windowMinutes}` : null,
  )
  const stats = data ?? node
  const describedError = error ? describeGraphError(error, 'load this service’s detail', 'traffic') : null

  return (
    <DetailShell
      title={node.label ?? node.id}
      subtitle={`${KIND_LABELS[node.kind] ?? node.kind ?? 'Node'}${node.local ? ' · this app' : ''}`}
      onClose={onClose}
    >
      <StatGrid stats={stats} />

      <dl className="mt-3 space-y-1.5 text-sm text-slate-300">
        {node.state && (
          <div className="flex gap-2">
            <dt className="w-32 shrink-0 text-slate-400">State</dt>
            <dd className="font-medium text-slate-100">{node.state}</dd>
          </div>
        )}
        {peer && (
          <div className="flex gap-2">
            <dt className="w-32 shrink-0 text-slate-400">Peer status</dt>
            <dd className="font-medium text-slate-100">
              {peer.state}
              {typeof peer.endpointCount === 'number' &&
                ` · ${peer.endpointCount} endpoint${peer.endpointCount === 1 ? '' : 's'} scanned`}
            </dd>
          </div>
        )}
        {typeof endpointCount === 'number' && (
          <div className="flex gap-2">
            <dt className="w-32 shrink-0 text-slate-400">Endpoints</dt>
            <dd className="font-medium text-slate-100">{endpointCount} known to APIScope</dd>
          </div>
        )}
        {node.lastSeenEpochMs && (
          <div className="flex gap-2">
            <dt className="w-32 shrink-0 text-slate-400">Last traffic</dt>
            <dd className="font-medium text-slate-100">
              {formatAgo(node.lastSeenEpochMs)} ({formatClock(node.lastSeenEpochMs)})
            </dd>
          </div>
        )}
      </dl>

      {endpointCount > 0 && onToggleExpand && (
        <SecondaryButton onClick={onToggleExpand} className="mt-3 w-full justify-center">
          {expanded ? (
            <>
              <ChevronUp size={14} aria-hidden="true" /> Hide endpoint nodes
            </>
          ) : (
            <>
              <ChevronDown size={14} aria-hidden="true" /> Show {endpointCount} endpoint
              {endpointCount === 1 ? '' : 's'} on the graph
            </>
          )}
        </SecondaryButton>
      )}

      {!fetchable && (
        <p className="mt-4 text-sm leading-relaxed text-slate-400">
          Per-operation detail and recent traces are only available for
          services. Select a connection into this {KIND_LABELS[node.kind]?.toLowerCase() ?? 'node'}{' '}
          to see the operations that reached it.
        </p>
      )}

      {fetchable && loading && (
        <p className="mt-4 flex items-center gap-2 text-sm text-slate-300" role="status">
          <Loader2 size={15} className="animate-spin text-violet-300" aria-hidden="true" />
          Loading operations and recent traces…
        </p>
      )}

      {fetchable && error && (
        <div className="mt-4">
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
        </div>
      )}

      {fetchable && data && (
        <>
          <DetailHeading>Operations in this window</DetailHeading>
          <OperationsTable
            operations={data.operations}
            emptyText="No operations recorded for this service in the selected window."
          />
          <DetailHeading>Recent traces</DetailHeading>
          <TraceSummaryList
            traces={data.recentTraces}
            onSelectTrace={onSelectTrace}
            selectedTraceId={selectedTraceId}
            emptyText="No recent traces for this service. Send it a request, then refresh."
          />
        </>
      )}
      {loadedAt && (
        <p className="mt-4 flex flex-wrap items-center gap-2 text-xs text-slate-400">
          Detail as of {new Date(loadedAt).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' })}
          <SecondaryButton onClick={reload} disabled={loading || refreshing}>
            <RefreshCw size={13} className={refreshing ? 'animate-spin' : ''} aria-hidden="true" />
            Refresh detail
          </SecondaryButton>
        </p>
      )}
    </DetailShell>
  )
}
