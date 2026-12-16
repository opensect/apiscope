import { useMemo, useState } from 'react'
import { Activity, RefreshCw, SearchX } from 'lucide-react'
import MethodBadge from '../MethodBadge'
import { Notice, SecondaryButton, StatePanel } from '../Notice'
import { fetchTraffic } from '../../api/graphApi'
import { useGraphResource } from '../../hooks/graph/useGraphResource'
import { DEFAULT_WINDOW_OPTIONS } from '../../hooks/graph/useTopology'
import { useNow } from '../../hooks/graph/useNow'
import { WindowSelector } from './GraphControls'
import { GraphErrorNotice, GraphErrorPanel, GraphLoading, GraphWarnings } from './GraphStates'
import { DetailHeading, EndpointLinks, StatGrid } from './DetailPanel'
import TrafficHeatmap from './TrafficHeatmap'
import TrafficChart from './TrafficChart'
import { formatAgo, formatClock, formatCount, formatMs, formatPercent } from './graphUtils'

/**
 * Traffic tab: busiest-endpoints heatmap over time buckets, plus a
 * per-endpoint chart (request bars, error markers, latency line).
 * Auto-refreshes at the backend's cadence, paused while hidden.
 */
export default function TrafficTab({ onOpenEndpoint }) {
  const [windowMinutes, setWindowMinutes] = useState(60)
  const [selectedKey, setSelectedKey] = useState(null)
  const [selectedBucket, setSelectedBucket] = useState(null)
  const now = useNow()
  const { data, loading, refreshing, error, reload } = useGraphResource(
    (signal) => fetchTraffic(windowMinutes, signal),
    `traffic:${windowMinutes}`,
    { keepPrevious: true, refreshSeconds: (payload) => payload?.refreshSeconds ?? null },
  )

  const endpoints = useMemo(
    () => [...(data?.endpoints ?? [])].sort((a, b) => (b.total ?? 0) - (a.total ?? 0)),
    [data],
  )
  const bucketStarts = useMemo(() => {
    const starts = new Set()
    for (const endpoint of endpoints) {
      for (const bucket of endpoint.buckets) starts.add(bucket.startEpochMs)
    }
    return [...starts].sort((a, b) => a - b)
  }, [endpoints])
  const selected =
    endpoints.find((endpoint) => `${endpoint.method} ${endpoint.path}` === selectedKey) ??
    endpoints[0] ??
    null
  const hasTraffic = endpoints.some((endpoint) => (endpoint.total ?? 0) > 0)

  const handleSelect = (endpoint, bucket) => {
    setSelectedKey(`${endpoint.method} ${endpoint.path}`)
    setSelectedBucket(bucket)
  }

  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-wrap items-center gap-3">
        <WindowSelector options={DEFAULT_WINDOW_OPTIONS} value={windowMinutes} onChange={setWindowMinutes} />
        <div className="ml-auto flex items-center gap-2">
          {data?.generatedAtEpochMs && (
            <p className="text-xs text-slate-400" role="status">
              Updated {formatAgo(data.generatedAtEpochMs, now)}
              {data.bucketSeconds ? ` · ${data.bucketSeconds}s buckets` : ''}
              {data.refreshSeconds ? ` · auto-refresh every ${data.refreshSeconds}s` : ''}
              {refreshing ? ' · refreshing…' : ''}
            </p>
          )}
          <SecondaryButton onClick={reload} disabled={loading || refreshing}>
            <RefreshCw size={14} className={refreshing ? 'animate-spin' : ''} aria-hidden="true" />
            Refresh
          </SecondaryButton>
        </div>
      </div>

      {loading && !data && <GraphLoading label="Loading endpoint traffic…" />}
      {error && !data && (
        <GraphErrorPanel error={error} what="load endpoint traffic" onRetry={reload} />
      )}
      {error && data && (
        <GraphErrorNotice error={error} what="refresh endpoint traffic" onRetry={reload} />
      )}
      {data && <GraphWarnings truncated={data.truncated} />}

      {data && !hasTraffic && (
        <StatePanel icon={SearchX} title="No traffic recorded yet">
          <p>
            No endpoint traffic was recorded in this window. Call one of your endpoints — from
            the API Explorer (“Try it out”), API Testing, or curl — and it will show up here as
            a heatmap row. If traffic still does not appear, check that distributed tracing is
            enabled and try a wider window.
            {data.retentionBuckets
              ? ` APIScope keeps the last ${data.retentionBuckets} buckets in memory.`
              : ''}
          </p>
        </StatePanel>
      )}

      {data && hasTraffic && (
        <>
          <section aria-label="Busiest endpoints heatmap">
            <h2 className="mb-2 flex items-center gap-2 text-sm font-semibold text-white">
              <Activity size={15} className="text-violet-300" aria-hidden="true" />
              Busiest endpoints
              <span className="text-xs font-normal text-slate-400">
                darker = more requests · red dot = errors in that bucket · click a cell to inspect
              </span>
            </h2>
            <TrafficHeatmap
              endpoints={endpoints}
              bucketStarts={bucketStarts}
              selectedKey={selected ? `${selected.method} ${selected.path}` : null}
              onSelect={handleSelect}
            />
          </section>

          {selected && (
            <section
              aria-label={`Traffic detail for ${selected.method} ${selected.path}`}
              className="rounded-xl border border-line bg-ink-850 p-4"
            >
              <div className="flex flex-wrap items-center gap-2">
                <MethodBadge method={selected.method} />
                <code className="min-w-0 flex-1 font-mono text-sm break-all text-slate-100">
                  {selected.path}
                </code>
              </div>
              <div className="mt-3 grid items-start gap-4 lg:grid-cols-[minmax(0,1fr)_300px]">
                <TrafficChart
                  endpoint={selected}
                  bucketStarts={bucketStarts}
                  selectedBucketStart={selectedBucket?.startEpochMs ?? null}
                  onSelectBucket={setSelectedBucket}
                />
                <div>
                  <StatGrid
                    stats={{
                      requests: selected.total,
                      errors: selected.errors,
                      errorRate: selected.errorRate,
                      avgMs: selected.avgMs,
                      p95Ms: selected.p95Ms,
                    }}
                  />
                  {selectedBucket && (
                    <p className="mt-3 rounded-lg border border-line bg-ink-900 px-3 py-2 text-sm text-slate-300">
                      Bucket {formatClock(selectedBucket.startEpochMs)}:{' '}
                      {formatCount(selectedBucket.requests)} requests,{' '}
                      {formatCount(selectedBucket.errors)} errors
                      {selectedBucket.avgMs != null &&
                        `, average ${formatMs(selectedBucket.avgMs)}`}
                      .
                    </p>
                  )}
                  <DetailHeading>Open this endpoint</DetailHeading>
                  <EndpointLinks
                    endpoints={[{ method: selected.method, path: selected.path }]}
                    onOpenEndpoint={onOpenEndpoint}
                  />
                  <p className="mt-2 text-xs text-slate-400">
                    {formatPercent(selected.errorRate)} of requests to this endpoint failed in
                    the selected window.
                  </p>
                </div>
              </div>
            </section>
          )}
        </>
      )}

      {data && hasTraffic && data.retentionBuckets && (
        <Notice tone="info" title="Traffic is kept in memory">
          <p>
            APIScope keeps the last {data.retentionBuckets} buckets
            {data.bucketSeconds ? ` of ${data.bucketSeconds} seconds` : ''} in memory, so
            restarting the app clears this history.
          </p>
        </Notice>
      )}
    </div>
  )
}
