import { useCallback, useRef, useState } from 'react'
import { executeTestRequest, generateMockData } from '../api/testing'
import { BODY_METHODS } from '../api/tryItApi'
import {
  describeExecuteError, describeMockError,
} from '../components/testing/testingErrors'
import {
  bodyTemplate, mergeHeaderRows, mergeParams, mockBodyText, mockNotice,
} from './apiTesterHelpers'
import { LIMITS } from '../constants/config'
import { useTokens } from './useTokens'

let nextRowId = 1
const headerRow = (name = '', value = '') => ({ id: nextRowId++, name, value })
const defaultHeaders = () => [headerRow('Content-Type', 'application/json')]

/**
 * API Testing state: selected endpoint, every editable input, mock-data
 * generation, sending, and this session's request history.
 *
 * Mock generation only fills fields — it never sends, every Generate /
 * Regenerate click is a fresh backend (LLM) call with no caching, and a
 * failure fills nothing and never wipes values the user typed. Fields
 * stay manually editable at all times. Sending happens only from send().
 */
export function useApiTester() {
  const { adminToken } = useTokens()
  const [endpoint, setEndpoint] = useState(null)
  const [pathParams, setPathParams] = useState({})
  const [queryParams, setQueryParams] = useState({})
  const [cookieParams, setCookieParams] = useState({})
  const [headerRows, setHeaderRows] = useState(defaultHeaders)
  const [body, setBody] = useState('')
  const [mock, setMock] = useState({ phase: 'idle', notice: null })
  const [execution, setExecution] = useState({ phase: 'idle', response: null, error: null })
  const [history, setHistory] = useState([])
  const busyRef = useRef(false)

  const selectEndpoint = useCallback((next) => {
    setEndpoint(next)
    setPathParams(Object.fromEntries((next.pathParams ?? []).map((name) => [name, ''])))
    setQueryParams(
      Object.fromEntries(
        [...(next.requiredQueryParams ?? []), ...(next.optionalQueryParams ?? [])].map(
          (name) => [name, ''],
        ),
      ),
    )
    setCookieParams(
      Object.fromEntries((next.cookieParams ?? []).map((param) => [param.name, ''])),
    )
    // Content-Type default plus one editable row per declared header param.
    setHeaderRows([
      ...defaultHeaders(),
      ...(next.headerParams ?? [])
        .filter((param) => param.name.toLowerCase() !== 'content-type')
        .map((param) => headerRow(param.name, '')),
    ])
    setBody(bodyTemplate(next))
    setMock({ phase: 'idle', notice: null })
    setExecution({ phase: 'idle', response: null, error: null })
  }, [])

  const setPathParam = useCallback(
    (name, value) => setPathParams((prev) => ({ ...prev, [name]: value })),
    [],
  )
  const setQueryParam = useCallback(
    (name, value) => setQueryParams((prev) => ({ ...prev, [name]: value })),
    [],
  )
  const setCookieParam = useCallback(
    (name, value) => setCookieParams((prev) => ({ ...prev, [name]: value })),
    [],
  )
  const updateHeaderRow = useCallback((id, patch) => {
    setHeaderRows((prev) => prev.map((row) => (row.id === id ? { ...row, ...patch } : row)))
  }, [])
  const addHeaderRow = useCallback(() => {
    setHeaderRows((prev) => [...prev, headerRow()])
  }, [])
  const removeHeaderRow = useCallback((id) => {
    setHeaderRows((prev) => prev.filter((row) => row.id !== id))
  }, [])

  const generateMock = useCallback(async () => {
    if (!endpoint || busyRef.current) return
    busyRef.current = true
    setMock({ phase: 'loading', notice: null })
    try {
      const result = await generateMockData(
        {
          httpMethod: endpoint.httpMethod,
          path: endpoint.path,
          serviceName: endpoint.serviceName ?? undefined,
        },
        adminToken || undefined,
      )
      const values = result?.values
      setPathParams((prev) => mergeParams(prev, values?.pathParams))
      setQueryParams((prev) => mergeParams(prev, values?.queryParams))
      setCookieParams((prev) => mergeParams(prev, values?.cookieParams))
      setHeaderRows((prev) => mergeHeaderRows(prev, values?.headers, headerRow))
      const mockBody = mockBodyText(values?.body)
      if (mockBody != null) setBody(mockBody)
      setMock({ phase: 'done', notice: mockNotice(result) })
    } catch (err) {
      // Typed values are untouched — only the error notice changes.
      setMock({ phase: 'error', notice: describeMockError(err) })
    } finally {
      busyRef.current = false
    }
  }, [endpoint, adminToken])

  const send = useCallback(
    async (bearerToken) => {
      if (!endpoint || busyRef.current) return
      busyRef.current = true
      setExecution({ phase: 'running', response: null, error: null })

      const headers = {}
      for (const row of headerRows) {
        if (row.name.trim()) headers[row.name.trim()] = row.value
      }
      const token = bearerToken?.trim()
      const hasAuthorization = Object.keys(headers).some(
        (name) => name.toLowerCase() === 'authorization',
      )
      if (token && !hasAuthorization) {
        headers.Authorization = token.startsWith('Bearer ') ? token : `Bearer ${token}`
      }
      // Cookie params travel as one Cookie header (unless the user wrote one).
      const cookiePairs = Object.entries(cookieParams)
        .filter(([, value]) => value !== '')
        .map(([name, value]) => `${name}=${value}`)
      const hasCookieHeader = Object.keys(headers).some(
        (name) => name.toLowerCase() === 'cookie',
      )
      if (cookiePairs.length > 0 && !hasCookieHeader) {
        headers.Cookie = cookiePairs.join('; ')
      }

      const snapshot = { endpoint, pathParams, queryParams, cookieParams, headerRows, body }
      const record = (status) =>
        setHistory((prev) =>
          [
            {
              id: nextRowId++,
              time: new Date(),
              httpMethod: endpoint.httpMethod,
              path: endpoint.path,
              status,
              snapshot,
            },
            ...prev,
          ].slice(0, LIMITS.testerHistoryLimit),
        )

      try {
        const response = await executeTestRequest(
          {
            httpMethod: endpoint.httpMethod,
            path: endpoint.path,
            pathParams,
            queryParams,
            headers,
            body: BODY_METHODS.has(endpoint.httpMethod) && body.trim() ? body : null,
          },
          adminToken || undefined,
        )
        setExecution({ phase: 'done', response, error: null })
        record(response?.status ?? null)
      } catch (err) {
        setExecution({ phase: 'error', response: null, error: describeExecuteError(err) })
        record(null)
      } finally {
        busyRef.current = false
      }
    },
    [endpoint, pathParams, queryParams, cookieParams, headerRows, body, adminToken],
  )

  /** Reloads a history entry's inputs (does not send anything). */
  const restoreHistory = useCallback((entry) => {
    const { snapshot } = entry
    setEndpoint(snapshot.endpoint)
    setPathParams(snapshot.pathParams)
    setQueryParams(snapshot.queryParams)
    setCookieParams(snapshot.cookieParams ?? {})
    setHeaderRows(snapshot.headerRows.map((row) => headerRow(row.name, row.value)))
    setBody(snapshot.body)
    setMock({ phase: 'idle', notice: null })
    setExecution({ phase: 'idle', response: null, error: null })
  }, [])

  const clearHistory = useCallback(() => setHistory([]), [])

  return {
    endpoint, selectEndpoint,
    pathParams, setPathParam,
    queryParams, setQueryParam,
    cookieParams, setCookieParam,
    headerRows, updateHeaderRow, addHeaderRow, removeHeaderRow,
    body, setBody,
    mock, generateMock,
    execution, send,
    history, restoreHistory, clearHistory,
  }
}
