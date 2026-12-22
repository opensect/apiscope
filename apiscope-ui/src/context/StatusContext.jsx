import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { fetchStatus } from '../api/statusApi'
import { StatusContext } from './status-context'
import { LIMITS } from '../constants/config'

/**
 * Single source of truth for backend health, shared by every view
 * (chat health banner, reindex flow, settings dialog, ...). There is
 * no app-wide status strip; failures surface as in-view banners.
 *
 * One poller for the whole app: GET /apiscope/api/status on the
 * LIMITS.statusPollMs cadence and whenever the window regains focus.
 * One transient failure must not flap the whole UI: the last-known
 * status is kept with stale=true, and phase only becomes 'unreachable'
 * after LIMITS.statusFailureThreshold consecutive failures (or when no
 * check has ever succeeded). The UI never shows a fake "Connected".
 *
 * Value: {
 *   phase: 'loading' | 'ready' | 'unreachable',
 *   status: normalized status payload | null,  // last known, even if stale
 *   stale: boolean,  // last check(s) failed but status is still shown
 *   error: { message, status? } | null,   // why the last check failed
 *   lastCheckedAt: Date | null,
 *   refreshing: boolean,
 *   refresh: () => void,
 * }
 */

export function StatusProvider({ children }) {
  const [phase, setPhase] = useState('loading')
  const [status, setStatus] = useState(null)
  const [error, setError] = useState(null)
  const [lastCheckedAt, setLastCheckedAt] = useState(null)
  const [refreshing, setRefreshing] = useState(false)
  const [stale, setStale] = useState(false)
  const failuresRef = useRef(0)
  const hasStatusRef = useRef(false)

  const abortRef = useRef(null)
  const requestSeqRef = useRef(0)

  const refresh = useCallback(async () => {
    const seq = ++requestSeqRef.current
    abortRef.current?.abort()
    const controller = new AbortController()
    abortRef.current = controller
    const timeout = setTimeout(() => controller.abort(), LIMITS.statusRequestTimeoutMs)
    setRefreshing(true)
    try {
      const data = await fetchStatus(controller.signal)
      if (requestSeqRef.current !== seq) return // a newer check superseded us
      failuresRef.current = 0
      hasStatusRef.current = true
      setStatus(data)
      setError(null)
      setStale(false)
      setPhase('ready')
    } catch (err) {
      if (requestSeqRef.current !== seq) return
      // Our own timeout abort lands here too; a superseding refresh has a
      // higher seq, so reaching here means this check genuinely failed.
      // Keep the last-known status (marked stale) until failures pile up.
      failuresRef.current += 1
      const unreachable =
        !hasStatusRef.current ||
        failuresRef.current >= LIMITS.statusFailureThreshold
      setStale(hasStatusRef.current && !unreachable)
      setPhase(unreachable ? 'unreachable' : 'ready')
      setError({
        status: err?.status ?? null,
        message:
          err?.name === 'AbortError'
            ? 'The status check timed out.'
            : err?.message ?? 'The status check failed.',
      })
    } finally {
      clearTimeout(timeout)
      if (requestSeqRef.current === seq) {
        setLastCheckedAt(new Date())
        setRefreshing(false)
      }
    }
  }, [])

  useEffect(() => {
    refresh()
    const interval = setInterval(() => {
      if (document.visibilityState === 'visible') refresh()
    }, LIMITS.statusPollMs)
    const onFocus = () => refresh()
    const onVisibility = () => {
      if (document.visibilityState === 'visible') refresh()
    }
    window.addEventListener('focus', onFocus)
    document.addEventListener('visibilitychange', onVisibility)
    return () => {
      clearInterval(interval)
      window.removeEventListener('focus', onFocus)
      document.removeEventListener('visibilitychange', onVisibility)
      abortRef.current?.abort()
      requestSeqRef.current += 1
    }
  }, [refresh])

  const value = useMemo(
    () => ({ phase, status, stale, error, lastCheckedAt, refreshing, refresh }),
    [phase, status, stale, error, lastCheckedAt, refreshing, refresh],
  )

  return <StatusContext.Provider value={value}>{children}</StatusContext.Provider>
}

