import { withAppBase } from '../constants/apiUrls'
import { LIMITS } from '../constants/config'
import { bearerHeader } from '../utils/authHeader'

/**
 * "Warm up metrics": fires one real request at every discovered endpoint
 * so Micrometer registers a data point for each and the metrics badges
 * show values instead of "Metrics not available".
 *
 * Safety shape:
 *   - DELETE endpoints are NEVER called (they would delete real data);
 *     they are counted as skipped and the UI says so up front.
 *   - At most LIMITS.warmupConcurrency calls run at once.
 *   - The bearer token, when set, is sent like Try It does.
 *   - The caller can cancel via an AbortSignal; in-flight calls abort
 *     and no further calls start.
 *   - Counting is honest: only 2xx counts as ok. Other HTTP answers are
 *     "responded with status N" (the endpoint was reached, but e.g. a
 *     400 for the placeholder values is not a success).
 *
 * POST/PUT/PATCH send an empty JSON object {}; path params become "_".
 * WARNING for callers: these are real requests against the host app, so
 * warming up can create or change data. The UI asks for confirmation.
 *
 * @returns {Promise<{ ok: number, responded: number,
 *   respondedStatuses: Record<number, number>, failed: number,
 *   skippedDelete: number, cancelled: boolean, total: number }>}
 *   total = endpoints actually attempted (DELETE excluded).
 */
export async function warmupAllEndpoints(endpoints, { token, signal, onProgress } = {}) {
  const eligible = endpoints.filter(
    (endpoint) => endpoint.httpMethod.toUpperCase() !== 'DELETE',
  )
  const result = {
    ok: 0,
    responded: 0,
    respondedStatuses: {},
    failed: 0,
    skippedDelete: endpoints.length - eligible.length,
    cancelled: false,
    total: eligible.length,
  }
  let done = 0
  let nextIndex = 0
  const authorization = bearerHeader(token)

  async function worker() {
    while (nextIndex < eligible.length) {
      if (signal?.aborted) {
        result.cancelled = true
        return
      }
      const endpoint = eligible[nextIndex]
      nextIndex += 1
      const url = withAppBase(endpoint.path.replace(/\{[^{}]+\}/g, '_'))
      const method = endpoint.httpMethod.toUpperCase()
      const needsBody = ['POST', 'PUT', 'PATCH'].includes(method)
      try {
        const response = await fetch(url, {
          method,
          headers: {
            'Content-Type': 'application/json',
            ...(authorization ? { Authorization: authorization } : {}),
          },
          body: needsBody ? '{}' : undefined,
          signal: signal
            ? AbortSignal.any([signal, AbortSignal.timeout(LIMITS.warmupRequestTimeoutMs)])
            : AbortSignal.timeout(LIMITS.warmupRequestTimeoutMs),
        })
        if (response.ok) {
          result.ok += 1
        } else {
          result.responded += 1
          result.respondedStatuses[response.status] =
            (result.respondedStatuses[response.status] ?? 0) + 1
        }
      } catch {
        if (signal?.aborted) result.cancelled = true
        else result.failed += 1
      } finally {
        done += 1
        onProgress?.(done, result.total)
      }
    }
  }

  const workers = Array.from(
    { length: Math.min(LIMITS.warmupConcurrency, eligible.length) },
    () => worker(),
  )
  await Promise.all(workers)
  if (signal?.aborted) result.cancelled = true
  return result
}
