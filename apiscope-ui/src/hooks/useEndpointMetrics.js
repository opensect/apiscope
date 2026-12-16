import { useEffect, useState } from 'react'
import { ENDPOINT_METRICS_URL } from '../constants/apiUrls'
import { LIMITS } from '../constants/config'

/**
 * Live metrics for one endpoint from the actuator proxy.
 *
 * Every outcome resolves `ready` to true — including HTTP errors (404 when
 * actuator is absent) and network failures, which resolve to
 * { available: false } so the UI shows "Metrics not available" instead of
 * a skeleton that never finishes.
 */
export function useEndpointMetrics(path, method) {
  const [metrics, setMetrics] = useState({
    avgResponseMs: null,
    successRate: null,
    totalRequests: null,
    available: false,
    ready: false,
  })

  useEffect(() => {
    let cancelled = false

    async function fetchMetrics() {
      try {
        const url =
          `${ENDPOINT_METRICS_URL}?uri=${encodeURIComponent(path)}` +
          `&method=${encodeURIComponent(method)}`
        const response = await fetch(url)
        if (cancelled) return
        if (!response.ok) {
          setMetrics((prev) => ({ ...prev, available: false, ready: true }))
          return
        }
        const data = await response.json()
        if (!cancelled) {
          setMetrics({
            avgResponseMs: data?.avgResponseMs ?? null,
            successRate: data?.successRate ?? null,
            totalRequests: data?.totalRequests ?? null,
            available: data?.available === true,
            ready: true,
          })
        }
      } catch {
        if (!cancelled) {
          setMetrics((prev) => ({ ...prev, available: false, ready: true }))
        }
      }
    }

    fetchMetrics()
    const interval = setInterval(() => {
      if (document.visibilityState === 'visible') fetchMetrics()
    }, LIMITS.metricsPollMs)
    return () => {
      cancelled = true
      clearInterval(interval)
    }
  }, [path, method])

  return metrics
}
