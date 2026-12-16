import { useCallback, useEffect, useRef, useState } from 'react'
import { fetchEndpoints } from '../api/endpointsApi'

/**
 * Loads the scanned endpoint list, with an explicit reload() for Retry
 * buttons. A failed reload keeps the previously loaded list (the view shows
 * an error notice above it) instead of blanking the page.
 *
 * @returns {{
 *   endpoints: Array<object>, loading: boolean, refreshing: boolean,
 *   error: (Error & {status?: number, kind?: string}) | null,
 *   reload: () => void,
 * }}
 */
export function useEndpoints() {
  const [endpoints, setEndpoints] = useState([])
  const [loading, setLoading] = useState(true)
  const [refreshing, setRefreshing] = useState(false)
  const [error, setError] = useState(null)
  const seqRef = useRef(0)

  const load = useCallback(async (isInitial) => {
    const seq = ++seqRef.current
    if (isInitial) setLoading(true)
    else setRefreshing(true)
    try {
      const data = await fetchEndpoints()
      if (seqRef.current !== seq) return
      setEndpoints(data)
      setError(null)
    } catch (err) {
      if (seqRef.current !== seq) return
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
    }
  }, [load])

  const reload = useCallback(() => load(false), [load])

  return { endpoints, loading, refreshing, error, reload }
}
