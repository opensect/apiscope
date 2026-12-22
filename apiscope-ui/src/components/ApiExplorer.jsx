import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import {
  AlertCircle, BookOpen, ChevronDown, ChevronRight, Loader2, RefreshCw,
  ScanSearch, Search, SearchX, X, Zap,
} from 'lucide-react'
import EndpointRow from './EndpointRow'
import WarmupNotice from './WarmupNotice'
import ServiceFilter from './ServiceFilter'
import PageHeader from './PageHeader'
import BearerTokenRow from './BearerTokenRow'
import { Notice, PrimaryButton, SecondaryButton, SkeletonRows, StatePanel } from './Notice'
import { ReindexAdminWarning, ReindexButton, ReindexOutcome } from './ReindexControl'
import { methodColor } from '../constants/methodColors'
import { useEndpoints } from '../hooks/useEndpoints'
import { useReindex } from '../hooks/useReindex'
import { useStatus } from '../hooks/useStatus'
import { useTokens } from '../hooks/useTokens'
import { warmupAllEndpoints } from '../api/warmupApi'
import { describeRequestError } from '../utils/errors'
import { endpointKey } from '../utils/endpointKey'
import { endpointService, isLocalEndpoint } from '../utils/serviceName'

/**
 * API Explorer: every endpoint the backend scanned, grouped by controller,
 * with search, method filter, Try It, Ask AI, metrics warm-up and reindex.
 * Loading, load-failure (with Retry), zero-endpoints and no-filter-matches
 * are four distinct, explained states.
 */
export default function ApiExplorer({ active = true, onAskAI, focusEndpoint, onFocusConsumed }) {
  const { endpoints, loading, refreshing, error, reload } = useEndpoints()
  const reindex = useReindex()
  const { phase: statusPhase, status, refresh: refreshStatus } = useStatus()
  const localServiceName = status?.localServiceName ?? status?.tracing?.serviceName

  const [search, setSearch] = useState('')
  const [filterMethod, setFilterMethod] = useState('ALL')
  const [filterService, setFilterService] = useState('ALL')
  const [collapsedGroups, setCollapsedGroups] = useState({})
  const [highlighted, setHighlighted] = useState(null)

  // Arriving from a chat source chip: filter to that endpoint and highlight
  // it, once — the highlight stays if the user then clears the search.
  useEffect(() => {
    // Wait for status so a source without a service name can be matched
    // to the local service exactly, instead of highlighting every
    // duplicate method+path across services.
    if (focusEndpoint && statusPhase !== 'loading') {
      setSearch(focusEndpoint.path)
      setFilterMethod(focusEndpoint.method)
      setFilterService(focusEndpoint.serviceName || 'ALL')
      setCollapsedGroups({})
      setHighlighted({
        method: focusEndpoint.method,
        path: focusEndpoint.path,
        serviceName: focusEndpoint.serviceName ?? localServiceName ?? null,
      })
      onFocusConsumed?.()
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [focusEndpoint, statusPhase])
  const { bearerToken: token, setBearerToken: setToken } = useTokens()
  // idle | confirm | running | done
  const [warmup, setWarmup] = useState({
    phase: 'idle', done: 0, total: 0, ok: 0, responded: 0,
    respondedStatuses: {}, failed: 0, skippedDelete: 0, cancelled: false,
  })
  const warmupAbortRef = useRef(null)

  const handleTokenChange = setToken

  const handleReload = useCallback(() => {
    reload()
    refreshStatus()
  }, [reload, refreshStatus])

  // Warm-up calls this app itself, so peer endpoints are excluded —
  // calling a peer path here would hit the wrong service.
  const localEndpoints = useMemo(
    () => endpoints.filter((endpoint) => isLocalEndpoint(endpoint, localServiceName)),
    [endpoints, localServiceName],
  )
  const eligibleWarmup = useMemo(
    () => localEndpoints.filter((e) => e.httpMethod.toUpperCase() !== 'DELETE'),
    [localEndpoints],
  )
  const skippedDeleteCount = localEndpoints.length - eligibleWarmup.length
  const runWarmup = useCallback(async () => {
    const controller = new AbortController()
    warmupAbortRef.current = controller
    setWarmup({
      phase: 'running', done: 0, total: eligibleWarmup.length, ok: 0,
      responded: 0, respondedStatuses: {}, failed: 0,
      skippedDelete: skippedDeleteCount, cancelled: false,
    })
    const result = await warmupAllEndpoints(localEndpoints, {
      token,
      signal: controller.signal,
      onProgress: (done, total) =>
        setWarmup((prev) => ({ ...prev, done, total })),
    })
    setWarmup((prev) => ({ ...prev, phase: 'done', ...result }))
  }, [localEndpoints, eligibleWarmup.length, skippedDeleteCount, token])
  const cancelWarmup = useCallback(() => warmupAbortRef.current?.abort(), [])

  const methods = useMemo(
    () => ['ALL', ...new Set(endpoints.map((endpoint) => endpoint.httpMethod))],
    [endpoints],
  )
  const methodCounts = useMemo(() => {
    const counts = {}
    for (const endpoint of endpoints) {
      counts[endpoint.httpMethod] = (counts[endpoint.httpMethod] ?? 0) + 1
    }
    return counts
  }, [endpoints])

  const services = useMemo(
    () => [
      'ALL',
      ...new Set(endpoints.map((endpoint) => endpointService(endpoint, localServiceName))),
    ],
    [endpoints, localServiceName],
  )
  const serviceCounts = useMemo(() => {
    const counts = {}
    for (const endpoint of endpoints) {
      const service = endpointService(endpoint, localServiceName)
      counts[service] = (counts[service] ?? 0) + 1
    }
    return counts
  }, [endpoints, localServiceName])

  const filtered = useMemo(() => {
    const query = search.trim().toLowerCase()
    return endpoints.filter((endpoint) => {
      const matchesMethod = filterMethod === 'ALL' || endpoint.httpMethod === filterMethod
      const matchesService =
        filterService === 'ALL' ||
        endpointService(endpoint, localServiceName) === filterService
      const matchesSearch =
        !query ||
        endpoint.path.toLowerCase().includes(query) ||
        endpoint.description?.toLowerCase().includes(query) ||
        endpoint.controllerName?.toLowerCase().includes(query) ||
        endpoint.methodName?.toLowerCase().includes(query) ||
        endpoint.serviceName?.toLowerCase().includes(query)
      return matchesMethod && matchesService && matchesSearch
    })
  }, [endpoints, search, filterMethod, filterService, localServiceName])

  const grouped = useMemo(() => {
    const groups = {}
    for (const endpoint of filtered) {
      const service = endpointService(endpoint, localServiceName)
      const controller = endpoint.controllerName || 'Other controllers'
      const key = services.length > 2 ? `${service} — ${controller}` : controller
      if (!groups[key]) groups[key] = []
      groups[key].push(endpoint)
    }
    return groups
  }, [filtered, localServiceName, services.length])

  const clearFilters = () => {
    setSearch('')
    setFilterMethod('ALL')
    setFilterService('ALL')
  }

  const loadError = error ? describeRequestError(error, 'load the endpoint list') : null
  const showAdminWarning =
    statusPhase === 'ready' &&
    status != null &&
    status.protection?.allowRemoteAdmin === true &&
    !status.protection?.adminTokenConfigured
  const showNotices =
    reindex.phase !== 'idle' ||
    warmup.phase !== 'idle' ||
    showAdminWarning ||
    (error && endpoints.length > 0)

  return (
    <div className="flex min-h-0 flex-1 flex-col bg-ink-900">
      <PageHeader
        icon={BookOpen}
        title="API Explorer"
        description={
          loading
            ? 'Loading the endpoints scanned from your app…'
            : `${endpoints.length} endpoint${endpoints.length === 1 ? '' : 's'} discovered across your services — expand one to see its inputs and outputs, try local ones, or ask the AI.`
        }
        actions={
          <>
            <SecondaryButton onClick={handleReload} disabled={loading || refreshing}>
              <RefreshCw size={14} className={refreshing ? 'animate-spin' : ''} aria-hidden="true" />
              Refresh list
            </SecondaryButton>
            <button
              type="button"
              onClick={() => setWarmup((prev) => ({ ...prev, phase: 'confirm' }))}
              disabled={loading || eligibleWarmup.length === 0 || warmup.phase === 'running'}
              title={
                eligibleWarmup.length === 0
                  ? 'No warmable endpoints: DELETE endpoints are never called by warm-up'
                  : 'Call every endpoint once (except DELETE) so metrics badges show real values'
              }
              className="inline-flex items-center gap-2 rounded-lg border border-line-strong bg-ink-800 px-3.5 py-2 text-sm font-semibold text-slate-200 transition-colors hover:border-amber-500/50 hover:text-white disabled:cursor-not-allowed disabled:opacity-50"
            >
              {warmup.phase === 'running' ? (
                <>
                  <Loader2 size={14} className="animate-spin" aria-hidden="true" />
                  Warming up {warmup.done}/{warmup.total}
                </>
              ) : (
                <>
                  <Zap size={14} aria-hidden="true" />
                  Warm Up Metrics
                </>
              )}
            </button>
            <ReindexButton reindex={reindex} label="Reindex AI" />
          </>
        }
      />

      {endpoints.length > 0 && (
        <div className="shrink-0 border-b border-line bg-ink-850/50 px-4 py-3 sm:px-6">
          <BearerTokenRow token={token} onTokenChange={handleTokenChange} />
          <div className="mt-3 flex flex-wrap items-center gap-2">
            <div className="flex min-w-56 flex-1 items-center gap-2 rounded-xl border border-line-strong bg-ink-800 px-3 py-2 focus-within:border-violet-500/60">
              <Search size={16} className="shrink-0 text-slate-400" aria-hidden="true" />
              <label htmlFor="apiscope-endpoint-search" className="sr-only">
                Search endpoints by path, description, controller, service or method
              </label>
              <input
                id="apiscope-endpoint-search"
                value={search}
                onChange={(event) => setSearch(event.target.value)}
                placeholder="Search by path, description, controller, service or method…"
                className="min-w-0 flex-1 bg-transparent text-sm text-slate-100 placeholder:text-slate-400"
              />
              {search && (
                <button
                  type="button"
                  onClick={() => setSearch('')}
                  aria-label="Clear search"
                  className="shrink-0 rounded-md p-0.5 text-slate-300 transition-colors hover:bg-white/10 hover:text-white"
                >
                  <X size={15} aria-hidden="true" />
                </button>
              )}
            </div>

            <div className="flex flex-wrap gap-1.5" role="group" aria-label="Filter by HTTP method">
              {methods.map((method) => {
                const active = filterMethod === method
                const color = method === 'ALL' ? null : methodColor(method)
                const count = method === 'ALL' ? endpoints.length : methodCounts[method]
                return (
                  <button
                    key={method}
                    type="button"
                    onClick={() => setFilterMethod(method)}
                    aria-pressed={active}
                    className={`rounded-lg px-3 py-2 text-xs font-bold tracking-wide transition-colors ${
                      active
                        ? `${color ? color.bg : 'bg-violet-600'} text-white`
                        : 'border border-line bg-ink-800 text-slate-300 hover:border-line-strong hover:text-white'
                    }`}
                  >
                    {method} <span className="font-semibold opacity-80">({count})</span>
                  </button>
                )
              })}
            </div>

            <ServiceFilter
              services={services}
              counts={serviceCounts}
              total={endpoints.length}
              active={filterService}
              onSelect={setFilterService}
            />

            <span className="text-sm text-slate-400" aria-live="polite">
              {filtered.length} result{filtered.length === 1 ? '' : 's'}
            </span>
          </div>
        </div>
      )}

      {showNotices && (
        <div className="flex shrink-0 flex-col gap-3 px-4 pt-4 sm:px-6">
          {error && endpoints.length > 0 && (
            <Notice
              tone="error"
              icon={AlertCircle}
              title={`${loadError.title} — showing the previously loaded list`}
              actions={
                <SecondaryButton onClick={handleReload} disabled={refreshing}>
                  <RefreshCw size={14} className={refreshing ? 'animate-spin' : ''} aria-hidden="true" />
                  Retry
                </SecondaryButton>
              }
            >
              <p>{loadError.message}</p>
            </Notice>
          )}

          <WarmupNotice
            warmup={warmup}
            endpointCount={eligibleWarmup.length}
            skippedDeleteCount={skippedDeleteCount}
            onConfirm={runWarmup}
            onCancel={cancelWarmup}
            onDismiss={() =>
              setWarmup({
                phase: 'idle', done: 0, total: 0, ok: 0, responded: 0,
                respondedStatuses: {}, failed: 0, skippedDelete: 0,
                cancelled: false,
              })
            }
          />

          <ReindexAdminWarning />
          <ReindexOutcome reindex={reindex} />
        </div>
      )}

      <div className="scrollbar-thin min-h-0 flex-1 overflow-y-auto px-4 py-5 sm:px-6">
        {loading ? (
          <div>
            <p className="mb-3 flex items-center gap-2 text-sm text-slate-300" role="status">
              <Loader2 size={15} className="animate-spin text-violet-300" aria-hidden="true" />
              Loading endpoints scanned from your Spring Boot app…
            </p>
            <SkeletonRows rows={6} label="Loading endpoints" />
          </div>
        ) : error && endpoints.length === 0 ? (
          <StatePanel
            tone="error"
            icon={AlertCircle}
            title={loadError.title}
            actions={
              <PrimaryButton onClick={handleReload} disabled={refreshing}>
                <RefreshCw size={14} className={refreshing ? 'animate-spin' : ''} aria-hidden="true" />
                Retry
              </PrimaryButton>
            }
          >
            <p>{loadError.message}</p>
            <p className="mt-2">
              Check that your Spring Boot app is running, then retry. The
              AI Chat view shows a banner with the backend/index/provider
              state if the problem continues.
            </p>
          </StatePanel>
        ) : endpoints.length === 0 ? (
          <StatePanel
            tone="warning"
            icon={ScanSearch}
            title="No endpoints were scanned"
            actions={
              <PrimaryButton onClick={handleReload} disabled={refreshing}>
                <RefreshCw size={14} className={refreshing ? 'animate-spin' : ''} aria-hidden="true" />
                Check again
              </PrimaryButton>
            }
          >
            <p>
              APIScope loaded, but its scanner found no REST endpoints in this app.
              This also happens for non-web applications with no web server.
              Check that this is a Spring Boot web application with{' '}
              <code className="rounded bg-ink-950 px-1.5 py-0.5 font-mono text-xs text-amber-200">
                @RestController
              </code>{' '}
              classes (or{' '}
              <code className="rounded bg-ink-950 px-1.5 py-0.5 font-mono text-xs text-amber-200">
                @Controller
              </code>{' '}
              with{' '}
              <code className="rounded bg-ink-950 px-1.5 py-0.5 font-mono text-xs text-amber-200">
                @ResponseBody
              </code>
              ), and that those controllers are being component-scanned. Restart the
              app after fixing it, then check again.
            </p>
          </StatePanel>
        ) : filtered.length === 0 ? (
          <StatePanel
            icon={SearchX}
            title="No endpoints match your search"
            actions={
              <PrimaryButton onClick={clearFilters}>
                <X size={14} aria-hidden="true" />
                Clear search &amp; filters
              </PrimaryButton>
            }
          >
            <p>
              None of the {endpoints.length} scanned endpoints match
              {search.trim() && (
                <>
                  {' '}
                  “<span className="font-medium text-slate-100">{search.trim()}</span>”
                </>
              )}
              {filterMethod !== 'ALL' && <> with method {filterMethod}</>}
              {filterService !== 'ALL' && <> in service {filterService}</>}. Try a
              shorter search, or clear the filters to see everything.
            </p>
          </StatePanel>
        ) : (
          Object.entries(grouped).map(([controller, controllerEndpoints]) => {
            // Huge lists start collapsed per controller; searching opens all.
            const defaultOpen = endpoints.length <= 150 || Boolean(search.trim())
            const open = collapsedGroups[controller] == null
              ? defaultOpen
              : !collapsedGroups[controller]
            return (
              <section key={controller} className="mb-7" aria-label={`Endpoints in ${controller}`}>
                <button
                  type="button"
                  onClick={() =>
                    setCollapsedGroups((prev) => ({ ...prev, [controller]: open }))
                  }
                  aria-expanded={open}
                  className="mb-3 flex w-full items-center gap-3 text-left"
                >
                  <span
                    className="h-5 w-1 shrink-0 rounded-full bg-gradient-to-b from-violet-400 to-purple-700"
                    aria-hidden="true"
                  />
                  <h2 className="min-w-0 truncate text-sm font-semibold tracking-wide text-white">
                    {controller}
                  </h2>
                  <span className="shrink-0 rounded-full border border-line bg-white/5 px-2 py-0.5 font-mono text-xs text-slate-300">
                    {controllerEndpoints.length}
                  </span>
                  <span className="h-px flex-1 bg-line" aria-hidden="true" />
                  {open ? (
                    <ChevronDown size={16} className="shrink-0 text-slate-400" aria-hidden="true" />
                  ) : (
                    <ChevronRight size={16} className="shrink-0 text-slate-400" aria-hidden="true" />
                  )}
                </button>
                {open && (
                  <div className="flex flex-col gap-2">
                    {controllerEndpoints.map((endpoint) => (
                      <EndpointRow
                        key={endpointKey(endpoint)}
                        endpoint={endpoint}
                        onAskAI={onAskAI}
                        token={token}
                        active={active}
                        localServiceName={localServiceName}
                        highlighted={
                          highlighted != null &&
                          endpoint.httpMethod === highlighted.method &&
                          endpoint.path === highlighted.path &&
                          (highlighted.serviceName == null ||
                            endpointService(endpoint, localServiceName) ===
                              highlighted.serviceName)
                        }
                      />
                    ))}
                  </div>
                )}
              </section>
            )
          })
        )}
      </div>
    </div>
  )
}
