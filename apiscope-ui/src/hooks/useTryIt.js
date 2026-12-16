import { useCallback, useState } from 'react'
import { executeTryIt } from '../api/tryItApi'

/**
 * State for one endpoint's "Try it out" panel: parameter values, request
 * body, and the last response ({ status, ok, body } — status 0 means no
 * response arrived; the panel explains that in plain English).
 */
export function useTryIt(endpoint, token) {
  const [body, setBody] = useState('')
  const [pathParams, setPathParams] = useState({})
  const [queryParams, setQueryParams] = useState({})
  const [response, setResponse] = useState(null)
  const [loading, setLoading] = useState(false)

  const setPathParam = useCallback((name, value) => {
    setPathParams((prev) => ({ ...prev, [name]: value }))
  }, [])

  const setQueryParam = useCallback((name, value) => {
    setQueryParams((prev) => ({ ...prev, [name]: value }))
  }, [])

  const execute = useCallback(async () => {
    setLoading(true)
    setResponse(null)
    try {
      const result = await executeTryIt({
        path: endpoint.path,
        httpMethod: endpoint.httpMethod,
        pathParams,
        queryParams,
        body,
        token,
      })
      setResponse(result)
    } finally {
      setLoading(false)
    }
  }, [endpoint.path, endpoint.httpMethod, pathParams, queryParams, body, token])

  return {
    body, setBody,
    pathParams, setPathParam,
    queryParams, setQueryParam,
    response, loading, execute,
  }
}
