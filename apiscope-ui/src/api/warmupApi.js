import { LIMITS } from '../constants/config'

/**
 * "Warm up metrics": fires one real request at every discovered endpoint so
 * Micrometer registers a data point for each and the metrics badges show
 * values instead of "Metrics not available".
 *
 * Per method: GET/DELETE hit the path directly (path params replaced with
 * "_"), POST/PUT/PATCH send an empty JSON object {}. A 400/404 still counts
 * as "reached the server" — only network failures/timeouts count as failed.
 *
 * WARNING for callers: these are real requests against the host app, so
 * warming up can create or change data. The UI asks for confirmation first.
 *
 * @param {Array<{ path: string, httpMethod: string }>} endpoints
 * @param {(done: number, total: number) => void} onProgress
 * @returns {Promise<{ ok: number, failed: number }>}
 */
export async function warmupAllEndpoints(endpoints, onProgress) {
  let ok = 0
  let failed = 0
  const total = endpoints.length

  await Promise.allSettled(
    endpoints.map(async (endpoint) => {
      const url = endpoint.path.replace(/\{[^}]+\}/g, '_')
      const method = endpoint.httpMethod.toUpperCase()
      const needsBody = ['POST', 'PUT', 'PATCH'].includes(method)
      try {
        await fetch(url, {
          method,
          headers: { 'Content-Type': 'application/json' },
          body: needsBody ? '{}' : undefined,
          signal: AbortSignal.timeout(LIMITS.warmupRequestTimeoutMs),
        })
        ok += 1
      } catch {
        failed += 1
      } finally {
        onProgress(ok + failed, total)
      }
    }),
  )

  return { ok, failed }
}
