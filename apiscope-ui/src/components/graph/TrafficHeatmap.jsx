import MethodBadge from '../MethodBadge'
import { formatClock, formatCount, formatMs, formatPercent } from './graphUtils'

/**
 * Busiest-endpoints heatmap: one row per endpoint, one column per time
 * bucket. Cell intensity grows with request volume; cells with errors
 * get a red tint and a red dot, so failures are not colour-only. Clicking
 * a cell or row selects the endpoint (and the bucket, for cells).
 */
export default function TrafficHeatmap({ endpoints, bucketStarts, selectedKey, onSelect }) {
  const maxRequests = Math.max(
    1,
    ...endpoints.flatMap((endpoint) => endpoint.buckets.map((bucket) => bucket.requests ?? 0)),
  )

  return (
    <div className="scrollbar-thin overflow-x-auto rounded-xl border border-line bg-ink-850">
      <table className="w-full border-collapse text-sm">
        <caption className="sr-only">
          Requests per endpoint per time bucket. Darker cells mean more requests; a red dot
          means errors occurred in that bucket. Summary:{' '}
          {endpoints
            .map(
              (endpoint) =>
                `${endpoint.method} ${endpoint.path}: ${endpoint.total ?? 0} requests, ${endpoint.errors ?? 0} errors`,
            )
            .join('; ')}
          . Select an endpoint row to inspect it; cells are clickable but
          not individual tab stops.
        </caption>
        <thead>
          <tr className="border-b border-line bg-ink-900">
            <th className="sticky left-0 z-10 bg-ink-900 px-3 py-2 text-left text-xs font-semibold tracking-widest text-slate-400 uppercase">
              Endpoint
            </th>
            {bucketStarts.map((start) => (
              <th
                key={start}
                className="px-1 py-2 text-center font-mono text-xs font-medium whitespace-nowrap text-slate-400"
              >
                {formatClock(start).slice(0, 5)}
              </th>
            ))}
            <th className="px-3 py-2 text-right text-xs font-semibold tracking-widest text-slate-400 uppercase">
              Total
            </th>
          </tr>
        </thead>
        <tbody>
          {endpoints.map((endpoint) => {
            const key = `${endpoint.method} ${endpoint.path}`
            const selected = key === selectedKey
            const bucketByStart = new Map(
              endpoint.buckets.map((bucket) => [bucket.startEpochMs, bucket]),
            )
            return (
              <tr
                key={key}
                className={`border-b border-line last:border-0 ${selected ? 'bg-violet-600/10' : ''}`}
              >
                <th className={`sticky left-0 z-10 px-3 py-1.5 text-left ${selected ? 'bg-ink-800' : 'bg-ink-850'}`}>
                  <button
                    type="button"
                    onClick={() => onSelect(endpoint, null)}
                    aria-current={selected ? 'true' : undefined}
                    className="flex max-w-72 items-center gap-2 rounded-lg px-1 py-1 text-left transition-colors hover:bg-white/5"
                  >
                    <MethodBadge method={endpoint.method} />
                    <span className="min-w-0">
                      <code className="block truncate font-mono text-[13px] text-slate-100">
                        {endpoint.path}
                      </code>
                      <span className="block text-xs font-normal text-slate-400">
                        {formatPercent(endpoint.errorRate)} errors · avg {formatMs(endpoint.avgMs)}
                      </span>
                    </span>
                  </button>
                </th>
                {bucketStarts.map((start) => {
                  const bucket = bucketByStart.get(start)
                  const requests = bucket?.requests ?? 0
                  const errors = bucket?.errors ?? 0
                  const intensity = requests / maxRequests
                  const background =
                    requests === 0
                      ? 'rgba(255,255,255,0.03)'
                      : errors > 0
                        ? `rgba(239, 68, 68, ${0.25 + intensity * 0.65})`
                        : `rgba(139, 92, 246, ${0.15 + intensity * 0.8})`
                  return (
                    <td key={start} className="p-0.5 text-center">
                      <button
                        type="button"
                        tabIndex={-1}
                        onClick={() => onSelect(endpoint, bucket ?? { startEpochMs: start, requests: 0, errors: 0 })}
                        aria-label={`${endpoint.method} ${endpoint.path} at ${formatClock(start)}: ${requests} requests, ${errors} errors`}
                        title={`${formatClock(start)} · ${formatCount(requests)} requests · ${formatCount(errors)} errors${bucket?.avgMs != null ? ` · avg ${formatMs(bucket.avgMs)}` : ''}`}
                        className="relative flex h-8 w-full min-w-9 items-center justify-center overflow-hidden rounded-md font-mono text-xs font-semibold text-white transition-transform hover:scale-105"
                      >
                        <svg
                          className="absolute inset-0 h-full w-full"
                          aria-hidden="true"
                          preserveAspectRatio="none"
                          viewBox="0 0 10 10"
                        >
                          <rect width="10" height="10" fill={background} />
                        </svg>
                        <span className="relative">{requests > 0 ? requests : ''}</span>
                        {errors > 0 && (
                          <span
                            aria-hidden="true"
                            className="absolute top-0.5 right-0.5 h-1.5 w-1.5 rounded-full bg-red-200 ring-1 ring-red-900"
                          />
                        )}
                      </button>
                    </td>
                  )
                })}
                <td className="px-3 py-1.5 text-right font-mono font-semibold text-slate-100">
                  {formatCount(endpoint.total)}
                  {endpoint.errors > 0 && (
                    <span className="block text-xs font-medium text-red-300">
                      {formatCount(endpoint.errors)} err
                    </span>
                  )}
                </td>
              </tr>
            )
          })}
        </tbody>
      </table>
    </div>
  )
}
