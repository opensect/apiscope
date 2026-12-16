import { formatDurationMs } from '../../constants/tracing'

/**
 * Turns a raw trace payload into a render-ready waterfall model:
 * one lane per service (first-appearance order), spans sorted by start,
 * each with parent depth and bar position/size as percentages of the
 * trace window. Defensive against missing/odd fields — a span with no
 * usable timestamps still renders as a minimum-width bar at its start.
 */
export function buildTraceModel(trace) {
  const spans = Array.isArray(trace?.spans) ? trace.spans.filter(Boolean) : []
  const byId = new Map(spans.map((span) => [span.spanId, span]))

  const startOf = (span) =>
    typeof span.startEpochMs === 'number' ? span.startEpochMs : null
  const endOf = (span) => {
    if (typeof span.endEpochMs === 'number') return span.endEpochMs
    const start = startOf(span)
    if (start != null && typeof span.durationMs === 'number') {
      return start + span.durationMs
    }
    return start
  }
  const durationOf = (span) => {
    if (typeof span.durationMs === 'number') return span.durationMs
    const start = startOf(span)
    const end = endOf(span)
    return start != null && end != null ? Math.max(0, end - start) : 0
  }

  const starts = spans.map(startOf).filter((value) => value != null)
  const ends = spans.map(endOf).filter((value) => value != null)
  const windowStart = starts.length ? Math.min(...starts) : 0
  const windowEnd = ends.length ? Math.max(...ends) : windowStart
  const totalMs = Math.max(0, windowEnd - windowStart)

  const depthOf = (span) => {
    let depth = 0
    let current = span
    const seen = new Set()
    while (
      current?.parentSpanId &&
      byId.has(current.parentSpanId) &&
      !seen.has(current.spanId)
    ) {
      seen.add(current.spanId)
      depth += 1
      current = byId.get(current.parentSpanId)
    }
    return depth
  }

  // Service-to-service latency: a client span wrapping a server span in
  // another service — the difference is network + queueing time.
  const latencyNoteOf = (span) => {
    if (span.kind !== 'client') return null
    const child = spans.find(
      (candidate) =>
        candidate.parentSpanId === span.spanId && candidate.kind === 'server',
    )
    if (!child) return null
    const clientMs = durationOf(span)
    const serverMs = durationOf(child)
    const overhead = Math.max(0, clientMs - serverMs)
    return (
      `client ${formatDurationMs(clientMs)} → server ` +
      `${formatDurationMs(serverMs)} in ${child.serviceName ?? 'peer'} · ` +
      `network/queue ≈ ${formatDurationMs(overhead)}`
    )
  }

  const lanes = []
  const laneByService = new Map()
  const sorted = [...spans].sort(
    (a, b) => (startOf(a) ?? 0) - (startOf(b) ?? 0),
  )
  for (const span of sorted) {
    const service = span.serviceName || 'Unknown service'
    if (!laneByService.has(service)) {
      const lane = { service, rows: [] }
      laneByService.set(service, lane)
      lanes.push(lane)
    }
    const start = startOf(span)
    const leftPct =
      totalMs > 0 && start != null
        ? Math.min(100, Math.max(0, ((start - windowStart) / totalMs) * 100))
        : 0
    const widthPct =
      totalMs > 0
        ? Math.min(100 - leftPct, (durationOf(span) / totalMs) * 100)
        : 100
    laneByService.get(service).rows.push({
      span,
      depth: depthOf(span),
      leftPct,
      // Keep even instant spans visible and clickable.
      widthPct: Math.max(widthPct, 0.6),
      durationMs: durationOf(span),
      latencyNote: latencyNoteOf(span),
    })
  }

  const services =
    Array.isArray(trace?.services) && trace.services.length > 0
      ? trace.services
      : lanes.map((lane) => lane.service)

  return { lanes, totalMs, spanCount: spans.length, services }
}
