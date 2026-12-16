import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { fetchStatus } from '../api/statusApi'
import { StatusContext } from './status-context'
import { LIMITS } from '../constants/config'

/**
 * Single source of truth for backend health, shared by the app shell
 * (status strip) and every view (chat banner, reindex flow, ...).
 *
 * One poller for the whole app: GET /apiscope/api/status every 10 seconds
 * and whenever the window regains focus. A failed check is reported as
 * phase 'unreachable' with the reason — the UI never shows a fake
 * "Connected".
 *
 * Value: {
 *   phase: 'loading' | 'ready' | 'unreachable',
 *   status: normalized status payload | null,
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
      setStatus(data)
      setError(null)
      setPhase('ready')
    } catch (err) {
      if (requestSeqRef.current !== seq) return
      // Our own timeout abort lands here too; a superseding refresh has a
      // higher seq, so reaching here means this check genuinely failed.
      setStatus(null)
      setPhase('unreachable')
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
    () => ({ phase, status, error, lastCheckedAt, refreshing, refresh }),
    [phase, status, error, lastCheckedAt, refreshing, refresh],
  )

  return <StatusContext.Provider value={value}>{children}</StatusContext.Provider>
}

