import { useEffect, useRef, useState } from 'react'
import { BarChart3, CheckCircle2, Zap } from 'lucide-react'
import { useEndpointMetrics } from '../hooks/useEndpointMetrics'

/**
 * Live metrics for one endpoint (avg response time + success rate).
 * Loading shows a skeleton; every failure — actuator absent (404), no
 * traffic yet, network error — resolves to the text "Metrics not
 * available" instead of spinning forever.
 */
export default function MetricsBadges({ path, method, active = true }) {
  // Only fetch for rows near the viewport in the active view — a long
  // Explorer must not fire a metrics request per endpoint up front.
  const rootRef = useRef(null)
  const [visible, setVisible] = useState(false)
  useEffect(() => {
    const element = rootRef.current
    if (!element || typeof IntersectionObserver === 'undefined') {
      setVisible(true)
      return undefined
    }
    const observer = new IntersectionObserver(
      (entries) => setVisible(entries.some((entry) => entry.isIntersecting)),
      { rootMargin: '240px' },
    )
    observer.observe(element)
    return () => observer.disconnect()
  }, [])
  const { avgResponseMs, successRate, totalRequests, available, ready } =
    useEndpointMetrics(path, method, active && visible)

  if (!ready) {
    return (
      <span ref={rootRef} className="inline-flex shrink-0 items-center gap-1.5" role="status" aria-label="Loading metrics">
        <span className="h-5 w-16 animate-pulse rounded-md bg-white/10" aria-hidden="true" />
        <span className="h-5 w-16 animate-pulse rounded-md bg-white/10" aria-hidden="true" />
      </span>
    )
  }

  if (!available || avgResponseMs == null || successRate == null) {
    return (
      <span
        ref={rootRef}
        className="inline-flex shrink-0 items-center gap-1.5 text-xs font-medium text-slate-400"
        title="No metrics for this endpoint yet. Metrics need spring-boot-starter-actuator and at least one request to the endpoint — try “Warm Up Metrics” above."
      >
        <BarChart3 size={13} aria-hidden="true" />
        Metrics not available
      </span>
    )
  }

  const responseTone =
    avgResponseMs < 30
      ? 'border-emerald-500/40 bg-emerald-500/10 text-emerald-200'
      : avgResponseMs < 100
        ? 'border-amber-500/40 bg-amber-500/10 text-amber-200'
        : 'border-red-500/40 bg-red-500/10 text-red-200'
  const rateTone =
    successRate >= 99
      ? 'border-emerald-500/40 bg-emerald-500/10 text-emerald-200'
      : successRate >= 95
        ? 'border-amber-500/40 bg-amber-500/10 text-amber-200'
        : 'border-red-500/40 bg-red-500/10 text-red-200'
  const requestsNote =
    totalRequests == null ? '' : ` across ${totalRequests} request${totalRequests === 1 ? '' : 's'}`

  return (
    <span ref={rootRef} className="inline-flex shrink-0 flex-wrap items-center gap-1.5">
      <span
        title={`Average response time${requestsNote} (Micrometer)`}
        className={`inline-flex items-center gap-1 rounded-md border px-2 py-0.5 font-mono text-xs font-semibold ${responseTone}`}
      >
        <Zap size={12} aria-hidden="true" />
        {Math.round(avgResponseMs)}ms avg
      </span>
      <span
        title={`Success rate${requestsNote} (Micrometer http.server.requests)`}
        className={`inline-flex items-center gap-1 rounded-md border px-2 py-0.5 font-mono text-xs font-semibold ${rateTone}`}
      >
        <CheckCircle2 size={12} aria-hidden="true" />
        {successRate}% success
      </span>
    </span>
  )
}
