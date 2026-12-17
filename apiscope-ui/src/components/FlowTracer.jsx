import { useId, useMemo, useState } from 'react'
import {
  AlertCircle, CheckCircle2, ChevronDown, Layers, ListOrdered, Loader2,
  MousePointerClick, Network, Play, RefreshCw, RotateCcw, ScanSearch,
  Search, SearchX, Square, Workflow, X, XCircle,
} from 'lucide-react'
import FlowStepCard from './FlowStepCard'
import MethodBadge from './MethodBadge'
import EndpointBadges from './EndpointBadges'
import PageHeader from './PageHeader'
import BearerTokenRow from './BearerTokenRow'
import DistributedTrace from './trace/DistributedTrace'
import AdminTokenPrompt from './AdminTokenPrompt'
import CopyButton from './CopyButton'
import { Notice, PrimaryButton, SecondaryButton, SkeletonRows, StatePanel } from './Notice'
import { useEndpoints } from '../hooks/useEndpoints'
import { useFlowTracer } from '../hooks/useFlowTracer'
import { useTokens } from '../hooks/useTokens'
import { useStatus } from '../hooks/useStatus'
import { isLocalEndpoint } from '../utils/serviceName'
import { BODY_METHODS } from '../api/tryItApi'
import { describeRequestError, httpStatusLabel } from '../utils/errors'
import { endpointKey } from '../utils/endpointKey'
import { extractPathParams, missingRequired } from '../utils/pathParams'
import { isSecretName } from '../utils/secretName'

const inputClass =
  'rounded-lg border border-line-strong bg-ink-800 px-3 py-2 font-mono text-sm text-slate-100 placeholder:text-slate-400 focus:border-violet-500/60 disabled:cursor-not-allowed disabled:opacity-60'
const labelClass = 'text-xs font-semibold tracking-widest text-slate-300 uppercase'

function HowItWorks() {
  const steps = [
    {
      icon: MousePointerClick,
      title: '1. Pick an endpoint',
      text: 'Choose one of the endpoints scanned from your app above.',
    },
    {
      icon: ListOrdered,
      title: '2. Fill in the request',
      text: 'Add path/query parameter values and a JSON body if the endpoint needs one.',
    },
    {
      icon: Workflow,
      title: '3. Send & Trace',
      text: 'Watch each controller, service and repository method fire live, with its inputs, outputs, SQL and timing.',
    },
  ]
  return (
    <section
      aria-label="How Flow Tracer works"
      className="rounded-xl border border-line bg-ink-850 p-5"
    >
      <h2 className="text-base font-semibold text-white">How Flow Tracer works</h2>
      <div className="mt-4 grid gap-4 sm:grid-cols-3">
        {steps.map(({ icon: Icon, title, text }) => (
          <div key={title} className="rounded-xl border border-line bg-ink-900 p-4">
            <span className="flex h-9 w-9 items-center justify-center rounded-lg border border-violet-500/30 bg-violet-600/15">
              <Icon size={17} className="text-violet-300" aria-hidden="true" />
            </span>
            <h3 className="mt-3 text-sm font-semibold text-white">{title}</h3>
            <p className="mt-1 text-sm leading-relaxed text-slate-300">{text}</p>
          </div>
        ))}
      </div>
      <p className="mt-4 text-sm leading-relaxed text-amber-200">
        Tracing sends a real request to your app, so POST, PUT, PATCH and DELETE
        traces can create, change or delete data — exactly like a normal API call.
      </p>
    </section>
  )
}

/**
 * Flow Tracer: pick an endpoint, send a real request, and watch the call
 * chain stream in. Endpoint-list loading/error/empty, execute errors
 * (400/403/404/network), unknown traces, lost connections and timeouts are
 * all explained in plain English with a retry.
 */
export default function FlowTracer({ active = true }) {
  const {
    endpoints, loading: endpointsLoading, refreshing: endpointsRefreshing,
    error: endpointsError, reload: reloadEndpoints,
  } = useEndpoints()
  const {
    steps, status, finalResponse, error, lastTraceId, send, retry, reset,
    stopWatching, needsAdminToken, submitAdminToken, dismissAdminToken,
  } = useFlowTracer()
  const { status: appStatus, phase: statusPhase } = useStatus()
  const localServiceName =
    appStatus?.localServiceName ?? appStatus?.tracing?.serviceName
  // Live tracing executes against this app itself; peer endpoints are
  // browsable/chat-able via aggregation but cannot be traced from here.
  const localEndpoints = useMemo(
    () => endpoints.filter((endpoint) => isLocalEndpoint(endpoint, localServiceName)),
    [endpoints, localServiceName],
  )
  const [mode, setMode] = useState('live') // 'live' | 'distributed'
  const [distributedTrace, setDistributedTrace] = useState({ traceId: null, nonce: 0 })

  const [selectedPath, setSelectedPath] = useState('')
  const [selectedMethod, setSelectedMethod] = useState('')
  const [selectedKey, setSelectedKey] = useState('')
  const [pathParams, setPathParams] = useState({})
  const [queryParams, setQueryParams] = useState({})
  const [body, setBody] = useState('')
  const [endpointSearch, setEndpointSearch] = useState('')
  const [stepSearch, setStepSearch] = useState('')
  const { bearerToken: token, setBearerToken: setToken } = useTokens()

  const searchId = useId()
  const selectId = useId()
  const bodyId = useId()
  const stepSearchId = useId()
  const uid = useId()

  const handleTokenChange = setToken

  const selectedEndpoint = useMemo(
    () => localEndpoints.find((e) => endpointKey(e) === selectedKey),
    [localEndpoints, selectedKey],
  )
  const pathParamNames = useMemo(
    () => extractPathParams(selectedPath),
    [selectedPath],
  )
  const missing = selectedEndpoint
    ? missingRequired({
        path: selectedPath,
        pathParams,
        requiredQueryParams: selectedEndpoint.requiredQueryParams,
        queryParams,
      })
    : []
  const selectedStale =
    selectedKey !== '' && !endpointsLoading && !selectedEndpoint
  const filteredEndpoints = useMemo(() => {
    const query = endpointSearch.trim().toLowerCase()
    if (!query) return localEndpoints
    return localEndpoints.filter(
      (endpoint) =>
        endpoint.path.toLowerCase().includes(query) ||
        endpoint.httpMethod.toLowerCase().includes(query) ||
        endpoint.controllerName?.toLowerCase().includes(query) ||
        endpoint.serviceName?.toLowerCase().includes(query) ||
        endpoint.description?.toLowerCase().includes(query),
    )
  }, [localEndpoints, endpointSearch])
  const groupedEndpoints = useMemo(() => {
    const groups = {}
    for (const endpoint of filteredEndpoints) {
      const key = endpoint.controllerName || 'Other controllers'
      if (!groups[key]) groups[key] = []
      groups[key].push(endpoint)
    }
    return groups
  }, [filteredEndpoints])

  const visibleSteps = useMemo(() => {
    const sorted = [...steps].sort((a, b) => a.stepIndex - b.stepIndex)
    const query = stepSearch.trim().toLowerCase()
    if (!query) return sorted
    return sorted.filter(
      (step) =>
        step.className?.toLowerCase().includes(query) ||
        step.methodName?.toLowerCase().includes(query) ||
        step.layer?.toLowerCase().includes(query),
    )
  }, [steps, stepSearch])

  const needsBody = BODY_METHODS.has(selectedMethod)
  const isRunning = status === 'running'
  const endpointsLoadError = endpointsError
    ? describeRequestError(endpointsError, 'load the endpoint list')
    : null

  const handleSelect = (event) => {
    // Value is the full endpoint identity: duplicate method+path pairs from
    // different controllers must stay selectable distinctly.
    const endpoint = localEndpoints.find((e) => endpointKey(e) === event.target.value)
    if (!endpoint) return
    setSelectedKey(event.target.value)
    setSelectedMethod(endpoint.httpMethod)
    setSelectedPath(endpoint.path)
    setPathParams({})
    setQueryParams({})
    setBody('')
  }

  const handleSend = () => {
    if (!selectedEndpoint || missing.length > 0) return
    setStepSearch('')
    send(
      {
        httpMethod: selectedMethod,
        path: selectedPath,
        pathParams,
        queryParams,
        body: needsBody ? body : null,
      },
      token,
    )
  }

  const viewDistributedTrace = () => {
    setDistributedTrace((prev) => ({ traceId: lastTraceId, nonce: prev.nonce + 1 }))
    setMode('distributed')
  }

  const handleReset = () => {
    reset()
    setStepSearch('')
  }

  const paramField = (param, values, setValues, prefix) => (
    <div key={`${prefix}-${param}`} className="flex items-center gap-2">
      <label
        htmlFor={`${uid}-${prefix}-${param}`}
        className="font-mono text-sm text-slate-300"
      >
        {prefix === 'path' ? `{${param}}` : `?${param}`}
      </label>
      <input
        id={`${uid}-${prefix}-${param}`}
        type={isSecretName(param) ? 'password' : 'text'}
        autoComplete="off"
        value={values[param] || ''}
        onChange={(event) =>
          setValues((prev) => ({ ...prev, [param]: event.target.value }))
        }
        placeholder={param}
        disabled={isRunning}
        className={`${inputClass} w-36`}
      />
    </div>
  )

  return (
    <div className="flex min-h-0 flex-1 flex-col bg-ink-900">
      <PageHeader
        icon={Workflow}
        title="Flow Tracer"
        description="Send a real request and watch every method it calls, live — or load a distributed trace across services"
        actions={
          (status === 'done' || status === 'error' || status === 'stopped') && (
            <SecondaryButton onClick={handleReset}>
              <RotateCcw size={14} aria-hidden="true" /> Reset trace
            </SecondaryButton>
          )
        }
      />

      <div className="scrollbar-thin min-h-0 flex-1 overflow-y-auto px-4 py-5 sm:px-6">
        <div className="mx-auto flex w-full max-w-5xl flex-col gap-6 pb-10">
          <div
            role="group"
            aria-label="Flow Tracer view"
            className="flex flex-wrap gap-2"
          >
            {[
              { id: 'live', label: 'Live trace', icon: Workflow },
              { id: 'distributed', label: 'Distributed trace', icon: Network },
            ].map(({ id, label, icon: Icon }) => (
              <button
                key={id}
                type="button"
                onClick={() => setMode(id)}
                aria-pressed={mode === id}
                className={`inline-flex items-center gap-2 rounded-lg px-3.5 py-2 text-sm font-semibold transition-colors ${
                  mode === id
                    ? 'bg-violet-600 text-white'
                    : 'border border-line-strong bg-ink-800 text-slate-200 hover:border-violet-500/50 hover:text-white'
                }`}
              >
                <Icon size={15} aria-hidden="true" />
                {label}
              </button>
            ))}
          </div>

          {/* Live trace stays mounted (hidden) so switching views keeps
              the request, steps and result exactly as they were. */}
          <div className={mode === 'live' ? 'flex flex-col gap-6' : 'hidden'}>
          <section
            aria-label="Trace request"
            className="overflow-hidden rounded-xl border border-line bg-ink-850"
          >
            <p className="flex items-center gap-2 border-b border-line bg-ink-900 px-4 py-3 text-xs font-semibold tracking-widest text-slate-300 uppercase">
              <Layers size={14} className="text-violet-300" aria-hidden="true" />
              Request to trace
            </p>

            <div className="flex flex-col gap-4 p-4">
              <BearerTokenRow token={token} onTokenChange={handleTokenChange} />

              {endpointsLoading ? (
                <div>
                  <p className="mb-3 flex items-center gap-2 text-sm text-slate-300" role="status">
                    <Loader2 size={15} className="animate-spin text-violet-300" aria-hidden="true" />
                    Loading endpoints scanned from your app…
                  </p>
                  <SkeletonRows rows={3} label="Loading endpoints" />
                </div>
              ) : endpointsError && endpoints.length === 0 ? (
                <Notice
                  tone="error"
                  icon={AlertCircle}
                  title={endpointsLoadError.title}
                  actions={
                    <SecondaryButton onClick={reloadEndpoints} disabled={endpointsRefreshing}>
                      <RefreshCw
                        size={14}
                        className={endpointsRefreshing ? 'animate-spin' : ''}
                        aria-hidden="true"
                      />
                      Retry loading endpoints
                    </SecondaryButton>
                  }
                >
                  <p>
                    {endpointsLoadError.message} Without the endpoint list there is
                    nothing to trace. The status strip at the top shows whether the
                    backend is reachable at all.
                  </p>
                </Notice>
              ) : localEndpoints.length === 0 ? (
                <StatePanel
                  tone="warning"
                  icon={ScanSearch}
                  title={
                    endpoints.length === 0
                      ? 'No endpoints were scanned'
                      : statusPhase === 'loading'
                        ? 'Checking which endpoints are local…'
                        : 'No local endpoints to trace'
                  }
                  actions={
                    <SecondaryButton onClick={reloadEndpoints} disabled={endpointsRefreshing}>
                      <RefreshCw
                        size={14}
                        className={endpointsRefreshing ? 'animate-spin' : ''}
                        aria-hidden="true"
                      />
                      Check again
                    </SecondaryButton>
                  }
                >
                  <p>
                    {endpoints.length > 0
                      ? 'The scanned endpoints all belong to peer services, and ' +
                        'tracing executes against this app itself, so there is ' +
                        'nothing to trace from here.'
                      : 'The scanner found no REST endpoints in this app, so there is ' +
                        'nothing to trace. Check that this is a Spring Boot app with '}{' '}
                    <code className="rounded bg-ink-950 px-1.5 py-0.5 font-mono text-xs text-amber-200">
                      @RestController
                    </code>{' '}
                    classes being component-scanned, restart it, then check again.
                  </p>
                </StatePanel>
              ) : (
                <>
                  {endpointsError && (
                    <Notice
                      tone="error"
                      icon={AlertCircle}
                      title={`${endpointsLoadError.title} — showing the previously loaded list`}
                      actions={
                        <SecondaryButton onClick={reloadEndpoints} disabled={endpointsRefreshing}>
                          <RefreshCw
                            size={14}
                            className={endpointsRefreshing ? 'animate-spin' : ''}
                            aria-hidden="true"
                          />
                          Retry
                        </SecondaryButton>
                      }
                    >
                      <p>{endpointsLoadError.message}</p>
                    </Notice>
                  )}

                  <div>
                    <label htmlFor={selectId} className={labelClass}>
                      Endpoint
                    </label>
                    <div className="mt-2 flex items-center gap-2 rounded-xl border border-line-strong bg-ink-800 px-3 py-2 focus-within:border-violet-500/60">
                      <Search size={15} className="shrink-0 text-slate-400" aria-hidden="true" />
                      <label htmlFor={searchId} className="sr-only">
                        Filter the endpoint list
                      </label>
                      <input
                        id={searchId}
                        value={endpointSearch}
                        onChange={(event) => setEndpointSearch(event.target.value)}
                        placeholder="Filter endpoints by path, method, controller…"
                        disabled={isRunning}
                        className="min-w-0 flex-1 bg-transparent text-sm text-slate-100 placeholder:text-slate-400 disabled:opacity-60"
                      />
                      {endpointSearch && (
                        <button
                          type="button"
                          onClick={() => setEndpointSearch('')}
                          aria-label="Clear endpoint filter"
                          className="shrink-0 rounded-md p-0.5 text-slate-300 transition-colors hover:bg-white/10 hover:text-white"
                        >
                          <X size={15} aria-hidden="true" />
                        </button>
                      )}
                    </div>

                    <div className="relative mt-2">
                      <select
                        id={selectId}
                        value={selectedKey}
                        onChange={handleSelect}
                        disabled={isRunning}
                        className="w-full appearance-none rounded-xl border border-line-strong bg-ink-800 px-3 py-2.5 pr-9 font-mono text-sm text-slate-100 focus:border-violet-500/60 disabled:cursor-not-allowed disabled:opacity-60"
                      >
                        <option value="" disabled>
                          {filteredEndpoints.length === 0
                            ? 'No endpoints match the filter'
                            : 'Select an endpoint to trace…'}
                        </option>
                        {Object.entries(groupedEndpoints).map(([controller, eps]) => (
                          <optgroup key={controller} label={controller}>
                            {eps.map((endpoint) => (
                              <option
                                key={endpointKey(endpoint)}
                                value={endpointKey(endpoint)}
                              >
                                [{endpoint.httpMethod}] {endpoint.path}
                                {endpoint.deprecated ? ' (deprecated)' : ''}
                                {endpoint.authRequired ? ' (auth required)' : ''}
                                {endpoint.serviceName ? ` — ${endpoint.serviceName}` : ''}
                              </option>
                            ))}
                          </optgroup>
                        ))}
                      </select>
                      <ChevronDown
                        size={16}
                        className="pointer-events-none absolute top-1/2 right-3 -translate-y-1/2 text-slate-400"
                        aria-hidden="true"
                      />
                    </div>

                    {endpointSearch && (
                      <p className="mt-1.5 flex flex-wrap items-center gap-2 text-xs text-slate-400">
                        {filteredEndpoints.length} result
                        {filteredEndpoints.length === 1 ? '' : 's'} for “{endpointSearch}”
                        {filteredEndpoints.length === 0 && (
                          <button
                            type="button"
                            onClick={() => setEndpointSearch('')}
                            className="font-semibold text-violet-300 underline underline-offset-2 hover:text-violet-200"
                          >
                            Clear filter
                          </button>
                        )}
                      </p>
                    )}

                    {selectedEndpoint && (
                      <p className="mt-2.5 flex flex-wrap items-center gap-2 text-sm text-slate-300">
                        <MethodBadge method={selectedEndpoint.httpMethod} />
                        <code className="font-mono break-all text-slate-100">
                          {selectedEndpoint.path}
                        </code>
                        <EndpointBadges endpoint={selectedEndpoint} showService />
                        {selectedEndpoint.description && (
                          <span className="text-slate-400">— {selectedEndpoint.description}</span>
                        )}
                      </p>
                    )}
                  </div>

                  {pathParamNames.length > 0 && (
                    <fieldset>
                      <legend className={labelClass}>Path parameters</legend>
                      <div className="mt-2 flex flex-wrap gap-3">
                        {pathParamNames.map((param) =>
                          paramField(param, pathParams, setPathParams, 'path'),
                        )}
                      </div>
                    </fieldset>
                  )}

                  {(selectedEndpoint?.requiredQueryParams?.length ?? 0) > 0 && (
                    <fieldset>
                      <legend className={labelClass}>
                        Query parameters
                        <span className="ml-2 tracking-normal text-red-300 normal-case">
                          * required
                        </span>
                      </legend>
                      <div className="mt-2 flex flex-wrap gap-3">
                        {selectedEndpoint.requiredQueryParams.map((param) =>
                          paramField(param, queryParams, setQueryParams, 'query'),
                        )}
                      </div>
                    </fieldset>
                  )}

                  {(selectedEndpoint?.optionalQueryParams?.length ?? 0) > 0 && (
                    <fieldset>
                      <legend className={labelClass}>Optional query parameters</legend>
                      <div className="mt-2 flex flex-wrap gap-3">
                        {selectedEndpoint.optionalQueryParams.map((param) =>
                          paramField(param, queryParams, setQueryParams, 'query'),
                        )}
                      </div>
                    </fieldset>
                  )}

                  {needsBody && (
                    <div>
                      <label htmlFor={bodyId} className={labelClass}>
                        Request body (JSON)
                        {selectedEndpoint?.requestBodyType && (
                          <span className="ml-2 font-mono tracking-normal text-slate-300 normal-case">
                            {selectedEndpoint.requestBodyType}
                          </span>
                        )}
                      </label>
                      <textarea
                        id={bodyId}
                        value={body}
                        onChange={(event) => setBody(event.target.value)}
                        rows={5}
                        spellCheck={false}
                        disabled={isRunning}
                        placeholder={'{\n  \n}'}
                        className="mt-2 w-full resize-y rounded-lg border border-line-strong bg-ink-950 px-3 py-2.5 font-mono text-sm text-emerald-200 placeholder:text-slate-400 focus:border-violet-500/60 disabled:opacity-60"
                      />
                    </div>
                  )}

                  {needsAdminToken && (
                    <AdminTokenPrompt
                      title="An admin token is required to start a trace"
                      actionLabel="start the trace"
                      rejected={needsAdminToken.rejected}
                      onSubmit={submitAdminToken}
                      onDismiss={dismissAdminToken}
                    />
                  )}
                  {selectedStale && (
                    <Notice tone="warning" title="That endpoint is no longer in the local list">
                      <p>
                        It may have been removed, or it belongs to a peer
                        service. Pick an endpoint from the list above —
                        Send &amp; Trace stays disabled until you do.
                      </p>
                    </Notice>
                  )}
                  {missing.length > 0 && !isRunning && (
                    <p role="status" className="text-sm font-medium text-amber-200">
                      Fill in {missing.join(', ')} before tracing —
                      required parameters are never sent blank or as
                      placeholder names.
                    </p>
                  )}

                  <div className="flex flex-wrap items-center gap-3">
                    <PrimaryButton
                      onClick={handleSend}
                      disabled={!selectedEndpoint || isRunning || missing.length > 0}
                    >
                      {isRunning ? (
                        <>
                          <Loader2 size={15} className="animate-spin" aria-hidden="true" />
                          Tracing…
                        </>
                      ) : (
                        <>
                          <Play size={15} aria-hidden="true" />
                          Send &amp; Trace
                        </>
                      )}
                    </PrimaryButton>
                    {isRunning && (
                      <SecondaryButton onClick={stopWatching}>
                        <Square size={14} aria-hidden="true" /> Stop watching
                      </SecondaryButton>
                    )}
                    {!selectedPath && !isRunning && (
                      <p className="text-sm text-slate-400">
                        Select an endpoint above to enable Send &amp; Trace.
                      </p>
                    )}
                    {isRunning && (
                      <p className="text-sm text-slate-300" role="status">
                        Request sent — waiting for execution steps. Stop
                        watching only closes this view; the backend request
                        may still finish.
                      </p>
                    )}
                    {status === 'stopped' && (
                      <p className="text-sm text-amber-200" role="status">
                        Stopped watching. The backend request was not
                        cancelled and may still have completed.
                      </p>
                    )}
                  </div>
                </>
              )}
            </div>
          </section>

          {status === 'idle' && steps.length === 0 && <HowItWorks />}

          {(steps.length > 0 || isRunning) && (
            <section aria-label="Execution flow">
              <div className="mb-3 flex flex-wrap items-center gap-3">
                <span
                  className="h-5 w-1 shrink-0 rounded-full bg-gradient-to-b from-violet-400 to-purple-700"
                  aria-hidden="true"
                />
                <h2 className="text-sm font-semibold tracking-wide text-white uppercase">
                  Execution flow
                </h2>
                <span className="font-mono text-xs text-slate-400">
                  {steps.length} step{steps.length === 1 ? '' : 's'}
                  {isRunning ? ' so far' : ''}
                </span>
                {isRunning && (
                  <Loader2 size={15} className="animate-spin text-violet-300" aria-hidden="true" />
                )}
              </div>

              {steps.length > 1 && (
                <div className="mb-4 flex items-center gap-2 rounded-xl border border-line-strong bg-ink-850 px-3 py-2 focus-within:border-violet-500/60">
                  <Search size={15} className="shrink-0 text-slate-400" aria-hidden="true" />
                  <label htmlFor={stepSearchId} className="sr-only">
                    Search trace steps by class, method or layer
                  </label>
                  <input
                    id={stepSearchId}
                    value={stepSearch}
                    onChange={(event) => setStepSearch(event.target.value)}
                    placeholder="Search steps by class, method, or layer…"
                    className="min-w-0 flex-1 bg-transparent text-sm text-slate-100 placeholder:text-slate-400"
                  />
                  {stepSearch && (
                    <>
                      <span className="shrink-0 text-xs text-slate-400">
                        {visibleSteps.length}/{steps.length}
                      </span>
                      <button
                        type="button"
                        onClick={() => setStepSearch('')}
                        aria-label="Clear step search"
                        className="shrink-0 rounded-md p-0.5 text-slate-300 transition-colors hover:bg-white/10 hover:text-white"
                      >
                        <X size={15} aria-hidden="true" />
                      </button>
                    </>
                  )}
                </div>
              )}

              <div className="flex flex-col items-stretch">
                {visibleSteps.map((step, index) => (
                  <FlowStepCard
                    key={`${step.traceId ?? 'step'}-${step.stepIndex}`}
                    step={step}
                    defaultExpanded={index === 0}
                    isLast={index === visibleSteps.length - 1 && !isRunning}
                  />
                ))}

                {isRunning && steps.length === 0 && (
                  <p className="flex items-center gap-2 py-4 text-sm text-slate-300" role="status">
                    <Loader2 size={15} className="animate-spin text-violet-300" aria-hidden="true" />
                    Waiting for the first method call…
                  </p>
                )}

                {stepSearch && visibleSteps.length === 0 && steps.length > 0 && (
                  <StatePanel
                    icon={SearchX}
                    title={`No steps match “${stepSearch}”`}
                    actions={
                      <SecondaryButton onClick={() => setStepSearch('')}>
                        <X size={14} aria-hidden="true" /> Clear step search
                      </SecondaryButton>
                    }
                  >
                    <p>Try a class name, method name, or a layer such as SERVICE.</p>
                  </StatePanel>
                )}

                {isRunning && steps.length > 0 && (
                  <div className="flex flex-col items-center py-2" aria-hidden="true">
                    <span className="h-5 w-px border-l-2 border-dashed border-violet-500/40" />
                    <span className="h-2 w-2 animate-pulse rounded-full bg-violet-400" />
                  </div>
                )}
              </div>
            </section>
          )}

          {status === 'error' && error && (
            <Notice
              tone="error"
              icon={AlertCircle}
              title={error.title}
              actions={
                <>
                  <PrimaryButton onClick={retry}>
                    <RefreshCw size={14} aria-hidden="true" /> Run the trace again
                  </PrimaryButton>
                  <SecondaryButton onClick={handleReset}>Dismiss</SecondaryButton>
                </>
              }
            >
              <p>{error.message}</p>
              {steps.length > 0 && (
                <p className="mt-1">
                  The {steps.length} step{steps.length === 1 ? '' : 's'} above did
                  complete before the failure.
                </p>
              )}
            </Notice>
          )}

          {finalResponse && (
            <section
              aria-label="Final response"
              className="overflow-hidden rounded-xl border border-line bg-ink-850"
            >
              <div className="flex flex-wrap items-center gap-3 border-b border-line bg-ink-900 px-4 py-3">
                <span
                  className={`inline-flex items-center gap-1.5 rounded-lg border px-2.5 py-1 text-sm font-bold ${
                    finalResponse.ok
                      ? 'border-emerald-500/40 bg-emerald-500/10 text-emerald-200'
                      : 'border-red-500/40 bg-red-500/10 text-red-200'
                  }`}
                >
                  {finalResponse.ok ? (
                    <CheckCircle2 size={15} aria-hidden="true" />
                  ) : (
                    <XCircle size={15} aria-hidden="true" />
                  )}
                  HTTP {httpStatusLabel(finalResponse.httpStatus)}
                </span>
                <span className="font-mono text-xs text-slate-400">
                  {finalResponse.totalMs}ms total · {finalResponse.stepCount} method
                  {finalResponse.stepCount === 1 ? '' : 's'} traced
                </span>
                {!finalResponse.ok && (
                  <span className="text-sm text-slate-300">
                    The endpoint answered with an error status — body below.
                  </span>
                )}
                <span className="ml-auto inline-flex flex-wrap items-center gap-2">
                  {lastTraceId && (
                    <SecondaryButton onClick={viewDistributedTrace}>
                      <Network size={14} aria-hidden="true" />
                      View distributed trace
                    </SecondaryButton>
                  )}
                  <CopyButton text={finalResponse.responseBody ?? ''} label="Copy response" />
                </span>
              </div>
              <pre className="scrollbar-thin max-h-[60vh] overflow-auto bg-ink-950 px-4 py-3 font-mono text-[13px] leading-relaxed whitespace-pre-wrap text-slate-200">
                {finalResponse.responseBody || '(empty response body)'}
              </pre>
            </section>
          )}
          </div>

          <div className={mode === 'distributed' ? '' : 'hidden'}>
            <DistributedTrace
              active={active && mode === 'distributed'}
              initialTraceId={distributedTrace.traceId}
              nonce={distributedTrace.nonce}
            />
          </div>
        </div>
      </div>
    </div>
  )
}
