import { useEffect, useId, useMemo, useState } from 'react'
import {
  AlertCircle,
  CheckCircle2,
  Loader2,
  MousePointerClick,
  Play,
  RefreshCw,
  RotateCcw,
  Square,
  Workflow,
} from 'lucide-react'
import BearerTokenRow from '../BearerTokenRow'
import AdminTokenPrompt from '../AdminTokenPrompt'
import MethodBadge from '../MethodBadge'
import { Notice, PrimaryButton, SecondaryButton, StatePanel } from '../Notice'
import { BODY_METHODS } from '../../api/tryItApi'
import { useEndpoints } from '../../hooks/useEndpoints'
import { useFlowTracer } from '../../hooks/useFlowTracer'
import { useStatus } from '../../hooks/useStatus'
import { useTokens } from '../../hooks/useTokens'
import { endpointKey } from '../../utils/endpointKey'
import { describeRequestError, httpStatusLabel } from '../../utils/errors'
import { isLocalEndpoint } from '../../utils/serviceName'
import { extractPathParams, missingRequired } from '../../utils/pathParams'
import { isSecretName } from '../../utils/secretName'
import FlowChain from './FlowChain'
import FullscreenRegion from './FullscreenRegion'
import FlowReplayBar from './FlowReplayBar'
import FlowNodeDetail from './FlowNodeDetail'
import { GraphLoading } from './GraphStates'
import { GraphSearch } from './GraphControls'

const inputClass =
  'rounded-lg border border-line-strong bg-ink-800 px-3 py-2 font-mono text-sm text-slate-100 placeholder:text-slate-400 focus:border-violet-500/60 disabled:cursor-not-allowed disabled:opacity-60'
const labelClass = 'text-xs font-semibold tracking-widest text-slate-400 uppercase'

/**
 * Request Flow tab: pick a local endpoint, send a real traced request,
 * and watch the controller → service → repository → SQL chain light up
 * live. Afterwards, scrub or play back through the steps.
 */
export default function RequestFlowTab({ active = true }) {
  const { endpoints, loading: endpointsLoading, error: endpointsError, reload: reloadEndpoints } =
    useEndpoints()
  const {
    steps, status, finalResponse, error, send, retry, reset,
    stopWatching, needsAdminToken, submitAdminToken, dismissAdminToken,
  } = useFlowTracer()
  const { status: appStatus, phase: statusPhase } = useStatus()
  const { bearerToken, setBearerToken } = useTokens()
  const localServiceName = appStatus?.localServiceName ?? appStatus?.tracing?.serviceName

  const [search, setSearch] = useState('')
  const [selectedKey, setSelectedKey] = useState('')
  const [pathParams, setPathParams] = useState({})
  const [queryParams, setQueryParams] = useState({})
  const [body, setBody] = useState('')
  const [selection, setSelection] = useState(null)
  const [replayCount, setReplayCount] = useState(null) // null = follow live / show all
  const [playing, setPlaying] = useState(false)
  const uid = useId()

  const localEndpoints = useMemo(
    () => endpoints.filter((endpoint) => isLocalEndpoint(endpoint, localServiceName)),
    [endpoints, localServiceName],
  )
  const filtered = useMemo(() => {
    const query = search.trim().toLowerCase()
    if (!query) return localEndpoints
    return localEndpoints.filter(
      (endpoint) =>
        endpoint.path.toLowerCase().includes(query) ||
        endpoint.httpMethod.toLowerCase().includes(query) ||
        endpoint.controllerName?.toLowerCase().includes(query) ||
        endpoint.description?.toLowerCase().includes(query),
    )
  }, [localEndpoints, search])
  const selectedEndpoint = localEndpoints.find((endpoint) => endpointKey(endpoint) === selectedKey)
  const sortedSteps = useMemo(
    () => [...steps].sort((a, b) => (a.stepIndex ?? 0) - (b.stepIndex ?? 0)),
    [steps],
  )
  const running = status === 'running'
  const shownCount = replayCount ?? sortedSteps.length
  const needsBody = selectedEndpoint ? BODY_METHODS.has(selectedEndpoint.httpMethod) : false
  const pathParamNames = useMemo(
    () => extractPathParams(selectedEndpoint?.path),
    [selectedEndpoint],
  )
  const missing = selectedEndpoint
    ? missingRequired({
        path: selectedEndpoint.path,
        pathParams,
        requiredQueryParams: selectedEndpoint.requiredQueryParams,
        queryParams,
      })
    : []
  const selectedStale =
    selectedKey !== '' && !endpointsLoading && !selectedEndpoint

  // Replay playback: advance the scrubber until it reaches the end.
  // Pauses while this tab/view is hidden.
  useEffect(() => {
    if (!active) setPlaying(false)
  }, [active])
  useEffect(() => {
    if (!playing || !active) return undefined
    const timer = setInterval(() => {
      setReplayCount((previous) => {
        const next = (previous ?? 0) + 1
        if (next >= sortedSteps.length) {
          setPlaying(false)
          return sortedSteps.length
        }
        return next
      })
    }, 750)
    return () => clearInterval(timer)
  }, [playing, sortedSteps.length, active])

  const handleSelectEndpoint = (event) => {
    setSelectedKey(event.target.value)
    setPathParams({})
    setQueryParams({})
    setBody('')
  }

  const handleRun = () => {
    if (!selectedEndpoint || missing.length > 0) return
    setSelection(null)
    setReplayCount(null)
    setPlaying(false)
    send(
      {
        httpMethod: selectedEndpoint.httpMethod,
        path: selectedEndpoint.path,
        pathParams,
        queryParams,
        body: needsBody ? body : null,
      },
      bearerToken,
    )
  }

  const handleReset = () => {
    reset()
    setSelection(null)
    setReplayCount(null)
    setPlaying(false)
  }

  const paramField = (param, values, setValues, prefix) => (
    <div key={`${prefix}-${param}`} className="flex items-center gap-2">
      <label htmlFor={`${uid}-${prefix}-${param}`} className="font-mono text-sm text-slate-300">
        {prefix === 'path' ? `{${param}}` : `?${param}`}
      </label>
      <input
        id={`${uid}-${prefix}-${param}`}
        type={isSecretName(param) ? 'password' : 'text'}
        autoComplete="off"
        value={values[param] || ''}
        onChange={(event) => setValues((prev) => ({ ...prev, [param]: event.target.value }))}
        placeholder={param}
        disabled={running}
        className={`${inputClass} w-36`}
      />
    </div>
  )

  return (
    <div className="flex flex-col gap-4">
      <section
        aria-label="Run a traced request"
        className="rounded-xl border border-line bg-ink-850 p-4"
      >
        <div className="flex flex-wrap items-end gap-3">
          <div className="min-w-56 flex-1">
            <label htmlFor={`${uid}-endpoint`} className={labelClass}>
              Endpoint (this app only)
            </label>
            <select
              id={`${uid}-endpoint`}
              value={selectedKey}
              onChange={handleSelectEndpoint}
              disabled={running || endpointsLoading}
              className={`${inputClass} mt-1.5 w-full`}
            >
              <option value="">Choose an endpoint…</option>
              {filtered.map((endpoint) => (
                <option key={endpointKey(endpoint)} value={endpointKey(endpoint)}>
                  [{endpoint.httpMethod}] {endpoint.path}
                  {endpoint.controllerName ? ` — ${endpoint.controllerName}` : ''}
                </option>
              ))}
            </select>
          </div>
          <GraphSearch
            label={`${uid}-search`}
            value={search}
            onChange={setSearch}
            placeholder="Filter endpoints…"
          />
          <PrimaryButton onClick={handleRun} disabled={!selectedEndpoint || running || missing.length > 0}>
            {running ? (
              <>
                <Loader2 size={15} className="animate-spin" aria-hidden="true" /> Tracing…
              </>
            ) : (
              <>
                <Play size={15} aria-hidden="true" /> Run request
              </>
            )}
          </PrimaryButton>
          {running && (
            <SecondaryButton onClick={stopWatching}>
              <Square size={14} aria-hidden="true" /> Stop watching
            </SecondaryButton>
          )}
          {(status === 'done' || status === 'error' || status === 'stopped') && (
            <SecondaryButton onClick={handleReset}>
              <RotateCcw size={14} aria-hidden="true" /> Reset
            </SecondaryButton>
          )}
        </div>

        {selectedEndpoint && (
          <p className="mt-3 flex flex-wrap items-center gap-2 text-sm text-slate-300">
            <MethodBadge method={selectedEndpoint.httpMethod} />
            <code className="font-mono break-all text-slate-100">{selectedEndpoint.path}</code>
            {selectedEndpoint.description && (
              <span className="text-slate-400">— {selectedEndpoint.description}</span>
            )}
          </p>
        )}
        {search && !endpointsLoading && (
          <p className="mt-2 text-xs text-slate-400">
            {filtered.length} endpoint{filtered.length === 1 ? '' : 's'} match “{search}”.
          </p>
        )}

        {needsAdminToken && (
          <div className="mt-3">
            <AdminTokenPrompt
              title="An admin token is required to start a trace"
              actionLabel="start the trace"
              rejected={needsAdminToken.rejected}
              onSubmit={submitAdminToken}
              onDismiss={dismissAdminToken}
            />
          </div>
        )}
        {selectedStale && (
          <p role="status" className="mt-3 text-sm font-medium text-amber-200">
            That endpoint is no longer in the local list — pick an endpoint
            above. Run stays disabled until you do.
          </p>
        )}
        {missing.length > 0 && !running && (
          <p role="status" className="mt-3 text-sm font-medium text-amber-200">
            Fill in {missing.join(', ')} before running — required
            parameters are never sent blank or as placeholder names.
          </p>
        )}
        {status === 'stopped' && (
          <p role="status" className="mt-3 text-sm text-amber-200">
            Stopped watching. The backend request was not cancelled and
            may still have completed.
          </p>
        )}

        {(pathParamNames.length > 0 ||
          (selectedEndpoint?.requiredQueryParams?.length ?? 0) > 0 ||
          (selectedEndpoint?.optionalQueryParams?.length ?? 0) > 0) && (
          <div className="mt-3 flex flex-wrap gap-3">
            {pathParamNames.map((param) => paramField(param, pathParams, setPathParams, 'path'))}
            {(selectedEndpoint?.requiredQueryParams ?? []).map((param) =>
              paramField(param, queryParams, setQueryParams, 'query'),
            )}
            {(selectedEndpoint?.optionalQueryParams ?? []).map((param) =>
              paramField(param, queryParams, setQueryParams, 'query'),
            )}
          </div>
        )}

        {needsBody && (
          <div className="mt-3">
            <label htmlFor={`${uid}-body`} className={labelClass}>
              Request body (JSON)
              {selectedEndpoint?.requestBodyType && (
                <span className="ml-2 font-mono tracking-normal text-slate-300 normal-case">
                  {selectedEndpoint.requestBodyType}
                </span>
              )}
            </label>
            <textarea
              id={`${uid}-body`}
              value={body}
              onChange={(event) => setBody(event.target.value)}
              rows={4}
              spellCheck={false}
              disabled={running}
              placeholder={'{\n  \n}'}
              className="mt-1.5 w-full resize-y rounded-lg border border-line-strong bg-ink-950 px-3 py-2.5 font-mono text-sm text-emerald-200 placeholder:text-slate-400 focus:border-violet-500/60 disabled:opacity-60"
            />
          </div>
        )}

        <div className="mt-3">
          <BearerTokenRow token={bearerToken} onTokenChange={setBearerToken} />
        </div>
        <p className="mt-3 text-xs leading-relaxed text-slate-400">
          Running sends a real request to your app, so POST, PUT, PATCH and DELETE endpoints
          really change data. Only this app’s own endpoints can be traced from here.
        </p>
      </section>

      {endpointsLoading && <GraphLoading label="Loading endpoints…" />}
      {endpointsError && !endpointsLoading && (
        <Notice
          tone="error"
          icon={AlertCircle}
          title={describeRequestError(endpointsError, 'load the endpoint list').title}
          actions={
            <SecondaryButton onClick={reloadEndpoints}>
              <RefreshCw size={14} aria-hidden="true" /> Try again
            </SecondaryButton>
          }
        >
          <p>{describeRequestError(endpointsError, 'load the endpoint list').message}</p>
        </Notice>
      )}
      {!endpointsLoading && !endpointsError && localEndpoints.length === 0 && (
        <StatePanel
          icon={Workflow}
          title={
            endpoints.length === 0
              ? 'No local endpoints found'
              : statusPhase === 'loading'
                ? 'Checking which endpoints are local…'
                : 'No local endpoints to trace'
          }
        >
          <p>
            {endpoints.length > 0
              ? 'The scanned endpoints all belong to peer services, and ' +
                'tracing executes against this app itself, so there is ' +
                'nothing to trace from here.'
              : 'APIScope has not scanned any endpoints in this app yet, so there is nothing to ' +
                'trace. Check that your controllers are on the classpath and APIScope is enabled, ' +
                'then reload.'}
          </p>
        </StatePanel>
      )}

      {error && (
        <Notice
          tone="error"
          icon={AlertCircle}
          title={error.title}
          actions={
            <SecondaryButton
              onClick={() => {
                setSelection(null)
                setReplayCount(null)
                setPlaying(false)
                retry()
              }}
            >
              <RefreshCw size={14} aria-hidden="true" /> Try again
            </SecondaryButton>
          }
        >
          <p>{error.message}</p>
        </Notice>
      )}

      {status === 'idle' && sortedSteps.length === 0 && !error && (
        <StatePanel icon={Workflow} title="No request traced yet">
          <p>
            Choose an endpoint above and press “Run request”. Each method the request calls —
            controller, service, repository and the SQL it runs — appears here as a node in
            the chain, lighting up live as it executes.
          </p>
        </StatePanel>
      )}

      {running && sortedSteps.length === 0 && (
        <p className="flex items-center gap-2 text-sm text-slate-300" role="status">
          <Loader2 size={15} className="animate-spin text-violet-300" aria-hidden="true" />
          Request sent — waiting for the first step…
        </p>
      )}

      {sortedSteps.length > 0 && (
        <FullscreenRegion label="Request flow">
          {({ isFullscreen }) => (
            <div className="flex min-h-0 flex-1 flex-col gap-4">
          <FlowReplayBar
            totalSteps={sortedSteps.length}
            shownCount={shownCount}
            playing={playing}
            disabled={running}
            inputId={`${uid}-replay`}
            onPlayPause={() => {
              if (playing) {
                setPlaying(false)
              } else {
                if (shownCount >= sortedSteps.length) setReplayCount(0)
                setPlaying(true)
              }
            }}
            onScrub={(count) => {
              setPlaying(false)
              setReplayCount(count)
            }}
            onShowAll={() => {
              setPlaying(false)
              setReplayCount(null)
            }}
          />

          <div
            className={`grid items-start gap-4 xl:grid-cols-[minmax(0,1fr)_370px] ${
              isFullscreen ? 'min-h-0 flex-1' : ''
            }`}
          >
            <div
              className={`rounded-xl border border-line bg-ink-900/40 p-4 ${
                isFullscreen
                  ? 'scrollbar-thin min-h-0 overflow-y-auto xl:max-h-[calc(100dvh-11.5rem)]'
                  : ''
              }`}
            >
              <FlowChain
                steps={sortedSteps}
                replayCount={shownCount}
                running={running}
                selectedId={selection?.id ?? null}
                onSelect={setSelection}
              />
            </div>
            <div
              className={`min-w-0 ${
                isFullscreen ? 'xl:h-[calc(100dvh-11.5rem)]' : ''
              }`}
            >
              {selection ? (
                <FlowNodeDetail selection={selection} onClose={() => setSelection(null)} />
              ) : (
                <StatePanel icon={MousePointerClick} title="Select a node">
                  <p>
                    Click any step — or a SQL branch — to see its inputs, outputs, duration and
                    queries. Use the replay scrubber to walk through the request again.
                  </p>
                </StatePanel>
              )}
            </div>
          </div>
            </div>
          )}
        </FullscreenRegion>
      )}

      {status === 'done' && finalResponse && (
        <Notice
          tone={finalResponse.ok ? 'success' : 'warning'}
          icon={CheckCircle2}
          title={`Request finished — HTTP ${httpStatusLabel(finalResponse.httpStatus)}${finalResponse.totalMs != null ? ` · ${finalResponse.totalMs}ms total` : ''}`}
        >
          {finalResponse.responseBody ? (
            <pre className="scrollbar-thin max-h-48 overflow-auto rounded-lg border border-line bg-ink-950 px-3 py-2.5 font-mono text-[13px] whitespace-pre-wrap text-slate-200">
              {finalResponse.responseBody}
            </pre>
          ) : (
            <p>The endpoint returned an empty response body.</p>
          )}
        </Notice>
      )}
    </div>
  )
}
