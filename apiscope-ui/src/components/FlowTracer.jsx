import { useMemo, useState } from 'react'
import {
  AlertCircle, Network, RefreshCw, RotateCcw, Workflow,
} from 'lucide-react'
import PageHeader from './PageHeader'
import DistributedTrace from './trace/DistributedTrace'
import HowItWorks from './flow/HowItWorks'
import TraceRequestForm from './flow/TraceRequestForm'
import ExecutionFlow from './flow/ExecutionFlow'
import FinalResponse from './flow/FinalResponse'
import { Notice, PrimaryButton, SecondaryButton } from './Notice'
import { useEndpoints } from '../hooks/useEndpoints'
import { useFlowTracer } from '../hooks/useFlowTracer'
import { useTokens } from '../hooks/useTokens'
import { useStatus } from '../hooks/useStatus'
import { isLocalEndpoint } from '../utils/serviceName'
import { BODY_METHODS } from '../api/tryItApi'
import { describeRequestError } from '../utils/errors'
import { endpointKey } from '../utils/endpointKey'
import { extractPathParams, missingRequired } from '../utils/pathParams'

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
    steps, stepsDropped, status, finalResponse, error, lastTraceId,
    send, retry, reset,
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
          <TraceRequestForm
            token={token}
            onTokenChange={setToken}
            endpoints={endpoints}
            endpointsLoading={endpointsLoading}
            endpointsRefreshing={endpointsRefreshing}
            endpointsError={endpointsError}
            endpointsLoadError={endpointsLoadError}
            reloadEndpoints={reloadEndpoints}
            localEndpoints={localEndpoints}
            statusPhase={statusPhase}
            endpointSearch={endpointSearch}
            setEndpointSearch={setEndpointSearch}
            filteredEndpoints={filteredEndpoints}
            groupedEndpoints={groupedEndpoints}
            selectedKey={selectedKey}
            selectedEndpoint={selectedEndpoint}
            selectedPath={selectedPath}
            selectedStale={selectedStale}
            onSelect={handleSelect}
            pathParamNames={pathParamNames}
            pathParams={pathParams}
            setPathParams={setPathParams}
            queryParams={queryParams}
            setQueryParams={setQueryParams}
            needsBody={needsBody}
            body={body}
            setBody={setBody}
            missing={missing}
            needsAdminToken={needsAdminToken}
            submitAdminToken={submitAdminToken}
            dismissAdminToken={dismissAdminToken}
            isRunning={isRunning}
            status={status}
            onSend={handleSend}
            onStopWatching={stopWatching}
          />

          {status === 'idle' && steps.length === 0 && <HowItWorks />}

          {(steps.length > 0 || isRunning) && (
            <ExecutionFlow
              steps={steps}
              stepsDropped={stepsDropped}
              visibleSteps={visibleSteps}
              isRunning={isRunning}
              stepSearch={stepSearch}
              setStepSearch={setStepSearch}
            />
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
            <FinalResponse
              finalResponse={finalResponse}
              lastTraceId={lastTraceId}
              onViewDistributedTrace={viewDistributedTrace}
            />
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
