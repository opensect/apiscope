import { useCallback, useEffect, useRef, useState } from 'react'

/**
 * Generic loader for one graph resource (topology, beans, node detail, …).
 *
 * - `fetcher(signal)` runs on mount, whenever `key` changes, and on reload().
 *   A null key means "nothing to load yet" (e.g. no node selected) and the
 *   hook stays idle with no data and no error.
 * - A failed reload keeps the previously loaded data (the view shows an
 *   error notice above it) instead of blanking the page. Changing `key`
 *   clears data first unless keepPrevious is set, so one node's detail is
 *   never shown under another node's name.
 * - `refreshSeconds(data)` optionally enables auto-refresh at the cadence
 *   the backend asked for. Refreshing pauses while the tab is hidden and
 *   catches up as soon as it becomes visible again.
 *
 * @returns {{ data: any, loading: boolean, refreshing: boolean,
 *   error: (Error & {status?: number, kind?: string}) | null,
 *   loadedAt: number|null, reload: () => void }}
 */
export function useGraphResource(fetcher, key, { keepPrevious = false, refreshSeconds } = {}) {
  const [data, setData] = useState(null)
  const [loading, setLoading] = useState(key != null)
  const [refreshing, setRefreshing] = useState(false)
  const [error, setError] = useState(null)
  const [loadedAt, setLoadedAt] = useState(null)

  const fetcherRef = useRef(fetcher)
  fetcherRef.current = fetcher
  const seqRef = useRef(0)
  const abortRef = useRef(null)

  const load = useCallback(async (isInitial) => {
    const seq = ++seqRef.current
    abortRef.current?.abort()
    const controller = new AbortController()
    abortRef.current = controller
    if (isInitial) setLoading(true)
    else setRefreshing(true)
    try {
      const result = await fetcherRef.current(controller.signal)
      if (seqRef.current !== seq) return
      setData(result)
      setError(null)
      setLoadedAt(Date.now())
    } catch (err) {
      if (seqRef.current !== seq || err?.name === 'AbortError') return
      setError(err)
    } finally {
      if (seqRef.current === seq) {
        setLoading(false)
        setRefreshing(false)
      }
    }
  }, [])

  useEffect(() => {
    if (key == null) {
      seqRef.current += 1
      abortRef.current?.abort()
      setData(null)
      setError(null)
      setLoading(false)
      setRefreshing(false)
      return undefined
    }
    if (!keepPrevious) setData(null)
    setError(null)
    load(true)
    return () => {
      seqRef.current += 1
      abortRef.current?.abort()
    }
    // keepPrevious is a mount-time choice, not a reactive input.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [key, load])

  const reload = useCallback(() => {
    if (key != null) load(false)
  }, [key, load])

  // Auto-refresh at the backend's cadence, paused while the tab is hidden.
  const cadence = refreshSeconds ? refreshSeconds(data) : null
  useEffect(() => {
    if (key == null || !cadence || !(cadence > 0)) return undefined
    const intervalMs = Math.min(120, Math.max(5, cadence)) * 1000
    const timer = setInterval(() => {
      if (!document.hidden) load(false)
    }, intervalMs)
    const onVisible = () => {
      if (!document.hidden) load(false)
    }
    document.addEventListener('visibilitychange', onVisible)
    return () => {
      clearInterval(timer)
      document.removeEventListener('visibilitychange', onVisible)
    }
  }, [key, cadence, load])

  return { data, loading, refreshing, error, loadedAt, reload }
}
