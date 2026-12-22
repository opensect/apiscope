import { useId } from 'react'
import {
  AlertCircle, ChevronDown, Layers, Loader2, Play, RefreshCw, ScanSearch,
  Search, Square, X,
} from 'lucide-react'
import MethodBadge from '../MethodBadge'
import EndpointBadges from '../EndpointBadges'
import BearerTokenRow from '../BearerTokenRow'
import AdminTokenPrompt from '../AdminTokenPrompt'
import { Notice, PrimaryButton, SecondaryButton, SkeletonRows, StatePanel } from '../Notice'
import { endpointKey } from '../../utils/endpointKey'
import { isSecretName } from '../../utils/secretName'

const inputClass =
  'rounded-lg border border-line-strong bg-ink-800 px-3 py-2 font-mono text-sm text-slate-100 focus:border-violet-500/60 disabled:cursor-not-allowed disabled:opacity-60'
const labelClass = 'text-xs font-semibold tracking-widest text-slate-300 uppercase'

/** One path/query parameter input (secret-looking names are masked). */
function ParamField({ param, values, onValuesChange, prefix, disabled, uid }) {
  return (
    <div className="flex items-center gap-2">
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
          onValuesChange((prev) => ({ ...prev, [param]: event.target.value }))
        }
        disabled={disabled}
        className={`${inputClass} w-36`}
      />
    </div>
  )
}

/**
 * The "Request to trace" form: endpoint picker, parameters, body and
 * Send & Trace. All state lives in FlowTracer; this only renders it.
 */
export default function TraceRequestForm({
  token, onTokenChange,
  endpoints, endpointsLoading, endpointsRefreshing, endpointsError,
  endpointsLoadError, reloadEndpoints, localEndpoints, statusPhase,
  endpointSearch, setEndpointSearch, filteredEndpoints, groupedEndpoints,
  selectedKey, selectedEndpoint, selectedPath, selectedStale, onSelect,
  pathParamNames, pathParams, setPathParams, queryParams, setQueryParams,
  needsBody, body, setBody, missing,
  needsAdminToken, submitAdminToken, dismissAdminToken,
  isRunning, status, onSend, onStopWatching,
}) {
  const searchId = useId()
  const selectId = useId()
  const bodyId = useId()
  const uid = useId()
  const handleSelect = onSelect
  const handleSend = onSend
  const stopWatching = onStopWatching
  const handleTokenChange = onTokenChange

  return (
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
            nothing to trace. Check that your Spring Boot app is running,
            then retry loading endpoints.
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
                {pathParamNames.map((param) => (
                  <ParamField
                    key={`path-${param}`}
                    param={param}
                    values={pathParams}
                    onValuesChange={setPathParams}
                    prefix="path"
                    disabled={isRunning}
                    uid={uid}
                  />
                ))}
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
                {selectedEndpoint.requiredQueryParams.map((param) => (
                  <ParamField
                    key={`query-${param}`}
                    param={param}
                    values={queryParams}
                    onValuesChange={setQueryParams}
                    prefix="query"
                    disabled={isRunning}
                    uid={uid}
                  />
                ))}
              </div>
            </fieldset>
          )}

          {(selectedEndpoint?.optionalQueryParams?.length ?? 0) > 0 && (
            <fieldset>
              <legend className={labelClass}>Optional query parameters</legend>
              <div className="mt-2 flex flex-wrap gap-3">
                {selectedEndpoint.optionalQueryParams.map((param) => (
                  <ParamField
                    key={`query-${param}`}
                    param={param}
                    values={queryParams}
                    onValuesChange={setQueryParams}
                    prefix="query"
                    disabled={isRunning}
                    uid={uid}
                  />
                ))}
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
                className="mt-2 w-full resize-y rounded-lg border border-line-strong bg-ink-950 px-3 py-2.5 font-mono text-sm text-emerald-200 focus:border-violet-500/60 disabled:opacity-60"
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
  )
}
