import { useId, useMemo, useState } from 'react'
import { AlertCircle, Check, RefreshCw, ScanSearch, Search, SearchX, X } from 'lucide-react'
import MethodBadge from '../MethodBadge'
import EndpointBadges from '../EndpointBadges'
import { endpointKey } from '../../utils/endpointKey'
import { Notice, SecondaryButton, SkeletonRows, StatePanel } from '../Notice'
import { describeRequestError } from '../../utils/errors'

/**
 * Searchable endpoint picker, grouped by controller. Loading, load error
 * (with retry), zero-endpoints and no-filter-matches are distinct states.
 * Selecting an endpoint only loads it into the form — nothing is sent.
 */
export default function EndpointPicker({
  endpoints, loading, refreshing, error, reload, selected, onSelect,
  disabled = false,
}) {
  const [search, setSearch] = useState('')
  const searchId = useId()

  const filtered = useMemo(() => {
    const query = search.trim().toLowerCase()
    if (!query) return endpoints
    return endpoints.filter(
      (endpoint) =>
        endpoint.path.toLowerCase().includes(query) ||
        endpoint.httpMethod.toLowerCase().includes(query) ||
        endpoint.controllerName?.toLowerCase().includes(query) ||
        endpoint.serviceName?.toLowerCase().includes(query) ||
        endpoint.description?.toLowerCase().includes(query),
    )
  }, [endpoints, search])

  const grouped = useMemo(() => {
    const groups = {}
    for (const endpoint of filtered) {
      const key = endpoint.controllerName || 'Other controllers'
      if (!groups[key]) groups[key] = []
      groups[key].push(endpoint)
    }
    return groups
  }, [filtered])

  // Method+path can repeat across controllers — identity includes both.
  const isSelected = (endpoint) =>
    selected != null && endpointKey(selected) === endpointKey(endpoint)
  const loadError = error ? describeRequestError(error, 'load the endpoint list') : null

  return (
    <section
      aria-label="Choose an endpoint to test"
      className="overflow-hidden rounded-xl border border-line bg-ink-850"
    >
      <div className="border-b border-line bg-ink-900 px-4 py-3">
        <div className="flex items-center gap-2">
          <h2 className="flex-1 text-sm font-semibold text-white">1. Choose an endpoint</h2>
          <SecondaryButton onClick={reload} disabled={loading || refreshing || disabled}>
            <RefreshCw size={14} className={refreshing ? 'animate-spin' : ''} aria-hidden="true" />
            Refresh
          </SecondaryButton>
        </div>
        <p className="mt-0.5 text-xs text-slate-400">
          {loading
            ? 'Loading endpoints scanned from your app…'
            : `${endpoints.length} endpoint${endpoints.length === 1 ? '' : 's'} scanned from your app`}
        </p>
        {endpoints.length > 0 && (
          <div className="mt-3 flex items-center gap-2 rounded-xl border border-line-strong bg-ink-800 px-3 py-2 focus-within:border-violet-500/60">
            <Search size={15} className="shrink-0 text-slate-400" aria-hidden="true" />
            <label htmlFor={searchId} className="sr-only">
              Search endpoints by path, method, controller or description
            </label>
            <input
              id={searchId}
              value={search}
              onChange={(event) => setSearch(event.target.value)}
              placeholder="Search endpoints…"
              className="min-w-0 flex-1 bg-transparent text-sm text-slate-100 placeholder:text-slate-400"
            />
            {search && (
              <button
                type="button"
                onClick={() => setSearch('')}
                aria-label="Clear endpoint search"
                className="shrink-0 rounded-md p-0.5 text-slate-300 transition-colors hover:bg-white/10 hover:text-white"
              >
                <X size={15} aria-hidden="true" />
              </button>
            )}
          </div>
        )}
      </div>

      <div className="scrollbar-thin max-h-[32rem] overflow-y-auto p-3 lg:max-h-[36rem]">
        {loading ? (
          <SkeletonRows rows={5} label="Loading endpoints" />
        ) : error && endpoints.length === 0 ? (
          <Notice
            tone="error"
            icon={AlertCircle}
            title={loadError.title}
            actions={
              <SecondaryButton onClick={reload} disabled={refreshing}>
                <RefreshCw size={14} className={refreshing ? 'animate-spin' : ''} aria-hidden="true" />
                Retry loading endpoints
              </SecondaryButton>
            }
          >
            <p>{loadError.message}</p>
          </Notice>
        ) : endpoints.length === 0 ? (
          <StatePanel
            tone="warning"
            icon={ScanSearch}
            title="No endpoints were scanned"
            actions={
              <SecondaryButton onClick={reload} disabled={refreshing}>
                <RefreshCw size={14} className={refreshing ? 'animate-spin' : ''} aria-hidden="true" />
                Check again
              </SecondaryButton>
            }
          >
            <p>
              The scanner found no REST endpoints in this app (this also
              happens for non-web applications with no web server), so there
              is nothing to test. Check that this is a Spring Boot web app with{' '}
              <code className="rounded bg-ink-950 px-1.5 py-0.5 font-mono text-xs text-amber-200">
                @RestController
              </code>{' '}
              classes being component-scanned, restart it, then check again.
            </p>
          </StatePanel>
        ) : filtered.length === 0 ? (
          <StatePanel
            icon={SearchX}
            title="No endpoints match your search"
            actions={
              <SecondaryButton onClick={() => setSearch('')}>
                <X size={14} aria-hidden="true" /> Clear search
              </SecondaryButton>
            }
          >
            <p>
              None of the {endpoints.length} scanned endpoints match “{search.trim()}”.
            </p>
          </StatePanel>
        ) : (
          Object.entries(grouped).map(([controller, controllerEndpoints]) => (
            <div key={controller} className="mb-4 last:mb-0">
              <h3 className="px-1 pb-1.5 text-xs font-semibold tracking-widest text-slate-400 uppercase">
                {controller}
              </h3>
              <ul className="flex flex-col gap-1">
                {controllerEndpoints.map((endpoint) => {
                  const active = isSelected(endpoint)
                  return (
                    <li key={endpointKey(endpoint)}>
                      <button
                        type="button"
                        disabled={disabled}
                        onClick={() => onSelect(endpoint)}
                        aria-current={active ? 'true' : undefined}
                        className={`flex w-full items-center gap-2.5 rounded-lg border px-3 py-2.5 text-left transition-colors disabled:cursor-not-allowed disabled:opacity-60 ${
                          active
                            ? 'border-violet-500/50 bg-violet-600/20'
                            : 'border-transparent hover:bg-white/5'
                        }`}
                      >
                        <MethodBadge method={endpoint.httpMethod} />
                        <span className="min-w-0 flex-1">
                          <code className="block truncate font-mono text-sm text-slate-100">
                            {endpoint.path}
                          </code>
                          {endpoint.description && (
                            <span className="block truncate text-xs text-slate-400">
                              {endpoint.description}
                            </span>
                          )}
                          <EndpointBadges endpoint={endpoint} showService />
                        </span>
                        {active && (
                          <Check size={16} className="shrink-0 text-violet-300" aria-hidden="true" />
                        )}
                      </button>
                    </li>
                  )
                })}
              </ul>
            </div>
          ))
        )}
      </div>
    </section>
  )
}
