import { formatClock, formatCount, formatMs } from './graphUtils'

const WIDTH = 760
const HEIGHT = 240
const PADDING = { top: 18, right: 44, bottom: 34, left: 44 }

/**
 * Selected-endpoint chart: request bars per bucket (red segment = the
 * error share, plus a red marker above buckets with errors) and an
 * average-latency line on its own scale. Pure SVG, labelled axes.
 */
export default function TrafficChart({ endpoint, bucketStarts, selectedBucketStart, onSelectBucket }) {
  const bucketByStart = new Map(endpoint.buckets.map((bucket) => [bucket.startEpochMs, bucket]))
  const buckets = bucketStarts.map(
    (start) => bucketByStart.get(start) ?? { startEpochMs: start, requests: 0, errors: 0, avgMs: null },
  )
  const maxRequests = Math.max(1, ...buckets.map((bucket) => bucket.requests ?? 0))
  const maxAvgMs = Math.max(1, ...buckets.map((bucket) => bucket.avgMs ?? 0))
  const plotWidth = WIDTH - PADDING.left - PADDING.right
  const plotHeight = HEIGHT - PADDING.top - PADDING.bottom
  const step = buckets.length > 0 ? plotWidth / buckets.length : plotWidth
  const barWidth = Math.max(3, Math.min(34, step * 0.62))
  const xFor = (index) => PADDING.left + step * index + step / 2
  const yRequests = (value) => PADDING.top + plotHeight - (value / maxRequests) * plotHeight
  const yLatency = (value) => PADDING.top + plotHeight - (value / maxAvgMs) * plotHeight
  // Latency line breaks across buckets with no data instead of
  // drawing a straight line over the gap.
  const latencySegments = []
  let currentSegment = []
  buckets.forEach((bucket, index) => {
    if (bucket.avgMs != null && bucket.requests > 0) {
      currentSegment.push(`${xFor(index)},${yLatency(bucket.avgMs)}`)
    } else if (currentSegment.length > 0) {
      latencySegments.push(currentSegment)
      currentSegment = []
    }
  })
  if (currentSegment.length > 0) latencySegments.push(currentSegment)
  const labelEvery = Math.max(1, Math.ceil(buckets.length / 8))

  const selectedIndex = buckets.findIndex(
    (bucket) => bucket.startEpochMs === selectedBucketStart,
  )
  const onKeyDown = (event) => {
    if (buckets.length === 0) return
    let next = null
    if (event.key === 'ArrowRight')
      next = Math.min(buckets.length - 1, (selectedIndex < 0 ? -1 : selectedIndex) + 1)
    if (event.key === 'ArrowLeft')
      next = Math.max(0, (selectedIndex < 0 ? buckets.length : selectedIndex) - 1)
    if (event.key === 'Home') next = 0
    if (event.key === 'End') next = buckets.length - 1
    if (next != null) {
      event.preventDefault()
      onSelectBucket(buckets[next])
    }
  }

  return (
    <div className="scrollbar-thin overflow-x-auto">
      <div
        tabIndex={0}
        role="group"
        onKeyDown={onKeyDown}
        aria-label={`Chart for ${endpoint.method} ${endpoint.path}: ${formatCount(endpoint.total)} requests, ${formatCount(endpoint.errors)} errors, average ${formatMs(endpoint.avgMs)}. Use left and right arrow keys to inspect time buckets.`}
      >
      <svg
        viewBox={`0 0 ${WIDTH} ${HEIGHT}`}
        className="min-w-[560px]"
        aria-hidden="true"
      >
        {/* Gridlines + request axis */}
        {[0, 0.5, 1].map((fraction) => {
          const y = PADDING.top + plotHeight * (1 - fraction)
          return (
            <g key={fraction}>
              <line x1={PADDING.left} x2={WIDTH - PADDING.right} y1={y} y2={y} stroke="rgba(255,255,255,0.09)" />
              <text x={PADDING.left - 6} y={y + 4} textAnchor="end" fontSize={12} fill="#94a3b8">
                {Math.round(maxRequests * fraction)}
              </text>
              <text x={WIDTH - PADDING.right + 6} y={y + 4} fontSize={12} fill="#7dd3fc">
                {formatMs(maxAvgMs * fraction)}
              </text>
            </g>
          )
        })}
        <text x={PADDING.left - 6} y={PADDING.top - 6} textAnchor="end" fontSize={12} fill="#94a3b8">
          req
        </text>
        <text x={WIDTH - PADDING.right + 6} y={PADDING.top - 6} fontSize={12} fill="#7dd3fc">
          avg
        </text>

        {buckets.map((bucket, index) => {
          const requests = bucket.requests ?? 0
          const errors = bucket.errors ?? 0
          const x = xFor(index) - barWidth / 2
          const barTop = yRequests(requests)
          const errorHeight = requests > 0 ? (errors / requests) * (PADDING.top + plotHeight - barTop) : 0
          const selected = bucket.startEpochMs === selectedBucketStart
          return (
            <g key={bucket.startEpochMs}>
              <rect
                x={xFor(index) - step / 2}
                y={PADDING.top}
                width={step}
                height={plotHeight}
                fill={selected ? 'rgba(139,92,246,0.14)' : 'transparent'}
                className="cursor-pointer"
                onClick={() => onSelectBucket(bucket)}
              >
                <title>
                  {`${formatClock(bucket.startEpochMs)} · ${requests} requests · ${errors} errors${bucket.avgMs != null ? ` · avg ${formatMs(bucket.avgMs)}` : ''}`}
                </title>
              </rect>
              {requests > 0 && (
                <>
                  <rect
                    x={x}
                    y={barTop}
                    width={barWidth}
                    height={PADDING.top + plotHeight - barTop}
                    rx={2}
                    fill="#8b5cf6"
                    fillOpacity={selected ? 1 : 0.78}
                    pointerEvents="none"
                  />
                  {errors > 0 && (
                    <rect
                      x={x}
                      y={PADDING.top + plotHeight - errorHeight}
                      width={barWidth}
                      height={errorHeight}
                      rx={2}
                      fill="#ef4444"
                      pointerEvents="none"
                    />
                  )}
                </>
              )}
              {errors > 0 && (
                <circle cx={xFor(index)} cy={Math.max(PADDING.top + 4, barTop - 8)} r={3.5} fill="#f87171" pointerEvents="none">
                  <title>{`${errors} errors in this bucket`}</title>
                </circle>
              )}
              {index % labelEvery === 0 && (
                <text
                  x={xFor(index)}
                  y={HEIGHT - PADDING.bottom + 18}
                  textAnchor="middle"
                  fontSize={12}
                  fill="#94a3b8"
                >
                  {formatClock(bucket.startEpochMs).slice(0, 5)}
                </text>
              )}
            </g>
          )
        })}

        {latencySegments
          .filter((segment) => segment.length > 1)
          .map((segment, index) => (
            <polyline
              key={index}
              points={segment.join(' ')}
              fill="none"
              stroke="#38bdf8"
              strokeWidth={2}
              strokeLinejoin="round"
            />
          ))}
        {buckets.map((bucket, index) =>
          bucket.avgMs != null && bucket.requests > 0 ? (
            <circle key={`lat-${bucket.startEpochMs}`} cx={xFor(index)} cy={yLatency(bucket.avgMs)} r={2.6} fill="#38bdf8" pointerEvents="none" />
          ) : null,
        )}
      </svg>
      </div>
      <details className="mt-2 px-1">
        <summary className="cursor-pointer text-xs font-semibold text-slate-300">
          Data table
        </summary>
        <table className="mt-2 w-full text-left text-xs text-slate-300">
          <thead>
            <tr>
              <th className="py-1 pr-3">Bucket</th>
              <th className="py-1 pr-3">Requests</th>
              <th className="py-1 pr-3">Errors</th>
              <th className="py-1">Average latency</th>
            </tr>
          </thead>
          <tbody>
            {buckets.map((bucket) => (
              <tr key={bucket.startEpochMs}>
                <td className="py-0.5 pr-3 font-mono">{formatClock(bucket.startEpochMs)}</td>
                <td className="py-0.5 pr-3">{formatCount(bucket.requests)}</td>
                <td className="py-0.5 pr-3">{formatCount(bucket.errors)}</td>
                <td className="py-0.5">{bucket.avgMs != null ? formatMs(bucket.avgMs) : '—'}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </details>
      <p className="mt-1 flex flex-wrap gap-x-4 gap-y-1 px-1 text-xs text-slate-400">
        <span className="flex items-center gap-1.5">
          <span className="h-2.5 w-2.5 rounded-sm bg-violet-500" aria-hidden="true" /> Requests per bucket
        </span>
        <span className="flex items-center gap-1.5">
          <span className="h-2.5 w-2.5 rounded-sm bg-red-500" aria-hidden="true" /> Error share / error marker
        </span>
        <span className="flex items-center gap-1.5">
          <span className="h-0.5 w-4 bg-sky-400" aria-hidden="true" /> Average latency (right axis)
        </span>
      </p>
    </div>
  )
}
