import { useCallback, useEffect, useRef, useState } from 'react'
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
import { useStatus } from './useStatus'
import { isSecretName } from '../utils/secretName'
import { bearerHeader } from '../utils/authHeader'
import { missingRequired } from '../utils/pathParams'

let nextRowId = 1
const headerRow = (name = '', value = '') => ({ id: nextRowId++, name, value })
const defaultHeaders = () => [headerRow('Content-Type', 'application/json')]

/** Blanks secret-looking JSON body fields before a history snapshot. */
function scrubBodySecrets(body) {
  if (!body?.trim()) return body
  try {
    const scrub = (value) => {
      if (Array.isArray(value)) return value.map(scrub)
      if (value && typeof value === 'object') {
        return Object.fromEntries(
          Object.entries(value).map(([name, inner]) => [
            name,
            isSecretName(name) ? '' : scrub(inner),
          ]),
        )
      }
      return value
    }
    return JSON.stringify(scrub(JSON.parse(body)), null, 2)
  } catch {
    // Not JSON: keep as-is only when nothing looks secret-bearing.
    return isSecretName(body) ? '' : body
  }
}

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
  const { adminToken, setAdminToken } = useTokens()
  const { status } = useStatus()
  // Last known aiService block, for mock-error copy only (ref, so the
  // status poll does not recreate the tester callbacks).
  const aiServiceRef = useRef(null)
  useEffect(() => {
    aiServiceRef.current = status?.aiService ?? null
  }, [status?.aiService])
  const [endpoint, setEndpoint] = useState(null)
  const [pathParams, setPathParams] = useState({})
  const [queryParams, setQueryParams] = useState({})
  const [cookieParams, setCookieParams] = useState({})
  const [headerRows, setHeaderRows] = useState(defaultHeaders)
  const [body, setBody] = useState('')
  const [mock, setMock] = useState({ phase: 'idle', notice: null })
  const [execution, setExecution] = useState({ phase: 'idle', response: null, error: null })
  const [history, setHistory] = useState([])
  const [busy, setBusy] = useState(false)
  // { action: 'send'|'mock', rejected } after a 403 — shared prompt.
  const [needsAdminToken, setNeedsAdminToken] = useState(null)
  const busyRef = useRef(false)
  const generationRef = useRef(0)
  const lastBearerRef = useRef(null)

  const setBusyBoth = (value) => {
    busyRef.current = value
    setBusy(value)
  }

  const selectEndpoint = useCallback((next) => {
    if (busyRef.current) return false // inputs are locked mid-flight
    generationRef.current += 1
    setNeedsAdminToken(null)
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
    return true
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

  const generateMock = useCallback(async (adminTokenOverride) => {
    if (!endpoint || busyRef.current) return
    const generation = ++generationRef.current
    const forEndpoint = endpoint
    setBusyBoth(true)
    setNeedsAdminToken(null)
    setMock({ phase: 'loading', notice: null })
    try {
      const result = await generateMockData(
        {
          httpMethod: forEndpoint.httpMethod,
          path: forEndpoint.path,
          serviceName: forEndpoint.serviceName ?? undefined,
        },
        adminTokenOverride ?? (adminToken || undefined),
      )
      if (generationRef.current !== generation) return // stale: drop
      const values = result?.values
      setPathParams((prev) => mergeParams(prev, values?.pathParams))
      setQueryParams((prev) => mergeParams(prev, values?.queryParams))
      setCookieParams((prev) => mergeParams(prev, values?.cookieParams))
      setHeaderRows((prev) => mergeHeaderRows(prev, values?.headers, headerRow))
      const mockBody = mockBodyText(values?.body)
      if (mockBody != null) setBody(mockBody)
      setMock({ phase: 'done', notice: mockNotice(result) })
    } catch (err) {
      if (generationRef.current !== generation) return
      if (err?.status === 403) {
        const hadToken = Boolean(adminTokenOverride ?? adminToken)
        if (hadToken) setAdminToken('')
        setMock({ phase: 'idle', notice: null })
        setNeedsAdminToken({ action: 'mock', rejected: hadToken })
        return
      }
      // Typed values are untouched — only the error notice changes.
      setMock({ phase: 'error', notice: describeMockError(err, aiServiceRef.current) })
    } finally {
      setBusyBoth(false)
    }
  }, [endpoint, adminToken, setAdminToken])

  const send = useCallback(
    async (bearerToken, adminTokenOverride) => {
      if (!endpoint || busyRef.current) return
      lastBearerRef.current = bearerToken ?? null
      const headerValues = Object.fromEntries(
        headerRows.filter((row) => row.name.trim()).map((row) => [row.name.trim(), row.value]),
      )
      const missing = missingRequired({
        path: endpoint.path,
        pathParams,
        requiredQueryParams: endpoint.requiredQueryParams,
        queryParams,
        requiredHeaders: (endpoint.headerParams ?? [])
          .filter((param) => param.required)
          .map((param) => param.name),
        headerValues,
        requiredCookies: (endpoint.cookieParams ?? [])
          .filter((param) => param.required)
          .map((param) => param.name),
        cookieParams,
      })
      if (missing.length > 0) {
        setExecution({
          phase: 'error',
          response: null,
          error: {
            title: 'Required inputs are missing',
            message: `Fill in ${missing.join(', ')} before sending — the request was not sent.`,
          },
        })
        return
      }
      const generation = ++generationRef.current
      const forEndpoint = endpoint
      setBusyBoth(true)
      setNeedsAdminToken(null)
      setExecution({ phase: 'running', response: null, error: null })

      const headers = {}
      for (const row of headerRows) {
        if (row.name.trim()) headers[row.name.trim()] = row.value
      }
      const authorization = bearerHeader(bearerToken)
      const hasAuthorization = Object.keys(headers).some(
        (name) => name.toLowerCase() === 'authorization',
      )
      if (authorization && !hasAuthorization) {
        headers.Authorization = authorization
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

      // History snapshots never retain secret-looking values.
      const scrubParams = (values) =>
        Object.fromEntries(
          Object.entries(values).map(([name, value]) => [
            name,
            isSecretName(name) ? '' : value,
          ]),
        )
      const snapshot = {
        endpoint: forEndpoint,
        pathParams: scrubParams(pathParams),
        queryParams: scrubParams(queryParams),
        // Cookie values are credentials whatever the cookie is called,
        // so history never keeps them (restoring asks for them again).
        cookieParams: Object.fromEntries(
          Object.keys(cookieParams).map((name) => [name, '']),
        ),
        headerRows: headerRows.map((row) => ({
          ...row,
          // Cookie/Authorization are always scrubbed, secret-looking
          // names too — history must never retain a credential.
          value:
            ['cookie', 'authorization'].includes(row.name.trim().toLowerCase()) ||
            isSecretName(row.name)
              ? ''
              : row.value,
        })),
        body: scrubBodySecrets(body),
      }
      const record = (status) =>
        setHistory((prev) =>
          [
            {
              id: nextRowId++,
              time: new Date(),
              httpMethod: forEndpoint.httpMethod,
              path: forEndpoint.path,
              status,
              snapshot,
            },
            ...prev,
          ].slice(0, LIMITS.testerHistoryLimit),
        )

      try {
        const response = await executeTestRequest(
          {
            httpMethod: forEndpoint.httpMethod,
            path: forEndpoint.path,
            pathParams,
            queryParams,
            headers,
            body: BODY_METHODS.has(forEndpoint.httpMethod) && body.trim() ? body : null,
          },
          adminTokenOverride ?? (adminToken || undefined),
        )
        if (generationRef.current !== generation) return
        setExecution({ phase: 'done', response, error: null })
        record(response?.status ?? null)
      } catch (err) {
        if (generationRef.current !== generation) return
        if (err?.status === 403) {
          const hadToken = Boolean(adminTokenOverride ?? adminToken)
          if (hadToken) setAdminToken('')
          setExecution({ phase: 'idle', response: null, error: null })
          setNeedsAdminToken({ action: 'send', rejected: hadToken })
          return
        }
        setExecution({ phase: 'error', response: null, error: describeExecuteError(err) })
        record(null)
      } finally {
        setBusyBoth(false)
      }
    },
    [endpoint, pathParams, queryParams, cookieParams, headerRows, body, adminToken, setAdminToken],
  )

  /** Saves the entered admin token (memory only) and retries the action. */
  const submitAdminToken = useCallback(
    (token) => {
      const trimmed = token.trim()
      if (!trimmed || !needsAdminToken) return
      const { action } = needsAdminToken
      setAdminToken(trimmed)
      setNeedsAdminToken(null)
      if (action === 'mock') generateMock(trimmed)
      else send(lastBearerRef.current, trimmed)
    },
    [needsAdminToken, generateMock, send, setAdminToken],
  )

  const dismissAdminToken = useCallback(() => setNeedsAdminToken(null), [])

  /** Reloads a history entry's inputs (does not send anything). */
  const restoreHistory = useCallback((entry) => {
    if (busyRef.current) return
    generationRef.current += 1
    setNeedsAdminToken(null)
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
    busy, needsAdminToken, submitAdminToken, dismissAdminToken,
    history, restoreHistory, clearHistory,
  }
}
