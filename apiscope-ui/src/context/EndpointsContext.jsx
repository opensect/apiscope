import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { fetchEndpoints } from '../api/endpointsApi'
import { EndpointsContext } from './endpoints-context'

/**
 * Single shared copy of the scanned endpoint list for every view
 * (Explorer, API Testing, Flow Tracer, Graph). Previously each view
 * fetched its own copy, so views disagreed and the backend got five
 * identical requests. One fetch on mount; reload() is shared too, so
 * refreshing anywhere updates everywhere. A failed reload keeps the
 * previously loaded list (views show an error notice above it).
 *
 * Value: { endpoints, loading, refreshing, error, reload }
 */
export function EndpointsProvider({ children }) {
  const [endpoints, setEndpoints] = useState([])
  const [loading, setLoading] = useState(true)
  const [refreshing, setRefreshing] = useState(false)
  const [error, setError] = useState(null)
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
      const data = await fetchEndpoints(controller.signal)
      if (seqRef.current !== seq) return
      setEndpoints(data)
      setError(null)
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
    load(true)
    return () => {
      seqRef.current += 1
      abortRef.current?.abort()
    }
  }, [load])

  const reload = useCallback(() => load(false), [load])

  const value = useMemo(
    () => ({ endpoints, loading, refreshing, error, reload }),
    [endpoints, loading, refreshing, error, reload],
  )

  return (
    <EndpointsContext.Provider value={value}>{children}</EndpointsContext.Provider>
  )
}
