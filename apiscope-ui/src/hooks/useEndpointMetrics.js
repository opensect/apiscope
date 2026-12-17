import { useEffect, useState } from 'react'
import { apiClient } from '../api/client'
import { ENDPOINT_METRICS_URL } from '../constants/apiUrls'
import { LIMITS } from '../constants/config'

/**
 * Live metrics for endpoints from the actuator proxy, via ONE shared
 * cache keyed by method+path.
 *
 * Why: an Explorer with 150 endpoints previously fired 150 requests
 * every poll, each row racing its own previous response. Now:
 *   - duplicate method+path rows share one entry and one request,
 *   - at most LIMITS.metricsConcurrency requests run at once (queue),
 *   - one shared poller refreshes entries that have active listeners,
 *   - hidden views / off-screen rows pass active=false and pause,
 *   - each entry has a sequence number + abort + timeout, so a slow
 *     stale response can never overwrite a newer one.
 *
 * Every outcome resolves `ready` to true — including HTTP errors (404
 * when actuator is absent) and network failures, which resolve to
 * { available: false } so the UI shows "Metrics not available".
 */

const EMPTY = {
  avgResponseMs: null,
  successRate: null,
  totalRequests: null,
  available: false,
  ready: false,
}

const entries = new Map() // key -> entry
let inFlight = 0
const queue = []
let pollTimer = null

function entryFor(path, method) {
  const key = `${method} ${path}`
  let entry = entries.get(key)
  if (!entry) {
    entry = {
      key,
      path,
      method,
      data: EMPTY,
      fetchedAt: 0,
      seq: 0,
      controller: null,
      queued: false,
      listeners: new Set(),
      activeCount: 0,
    }
    entries.set(key, entry)
  }
  return entry
}

function notify(entry) {
  for (const listener of entry.listeners) listener(entry.data)
}

async function runFetch(entry) {
  const seq = ++entry.seq
  const controller = new AbortController()
  entry.controller = controller
  inFlight += 1
  try {
    const url =
      `${ENDPOINT_METRICS_URL}?uri=${encodeURIComponent(entry.path)}` +
      `&method=${encodeURIComponent(entry.method)}`
    const { data } = await apiClient(url, {
      signal: controller.signal,
      timeoutMs: LIMITS.metricsRequestTimeoutMs,
    })
    if (entry.seq !== seq) return
    entry.data = {
      avgResponseMs: data?.avgResponseMs ?? null,
      successRate: data?.successRate ?? null,
      totalRequests: data?.totalRequests ?? null,
      available: data?.available === true,
      ready: true,
    }
  } catch (err) {
    if (entry.seq !== seq || err?.name === 'AbortError') return
    entry.data = { ...entry.data, available: false, ready: true }
  } finally {
    inFlight -= 1
    if (entry.controller === controller) entry.controller = null
    entry.fetchedAt = Date.now()
    notify(entry)
    pumpQueue()
  }
}

function pumpQueue() {
  while (inFlight < LIMITS.metricsConcurrency && queue.length > 0) {
    const entry = queue.shift()
    entry.queued = false
    if (entry.activeCount > 0) runFetch(entry)
  }
}

function scheduleFetch(entry, force = false) {
  if (entry.controller || entry.queued) return
  const fresh = Date.now() - entry.fetchedAt < LIMITS.metricsPollMs
  if (!force && entry.data.ready && fresh) return
  entry.queued = true
  queue.push(entry)
  pumpQueue()
}

function ensurePoller() {
  if (pollTimer != null) return
  pollTimer = setInterval(() => {
    if (document.visibilityState !== 'visible') return
    let anyActive = false
    for (const entry of entries.values()) {
      if (entry.activeCount > 0) {
        anyActive = true
        scheduleFetch(entry, true)
      }
    }
    if (!anyActive) {
      clearInterval(pollTimer)
      pollTimer = null
    }
  }, LIMITS.metricsPollMs)
}

export function useEndpointMetrics(path, method, active = true) {
  const [metrics, setMetrics] = useState(() => entryFor(path, method).data)

  useEffect(() => {
    const entry = entryFor(path, method)
    setMetrics(entry.data)
    if (!active) return undefined
    const listener = (data) => setMetrics(data)
    entry.listeners.add(listener)
    entry.activeCount += 1
    ensurePoller()
    scheduleFetch(entry)
    return () => {
      entry.listeners.delete(listener)
      entry.activeCount -= 1
      if (entry.activeCount <= 0) {
        // Nobody is watching: abort in-flight work and drop from queue.
        entry.seq += 1
        entry.controller?.abort()
        entry.controller = null
        entry.fetchedAt = 0
      }
    }
  }, [path, method, active])

  return metrics
}
