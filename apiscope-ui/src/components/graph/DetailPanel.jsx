import { ExternalLink, X } from 'lucide-react'
import MethodBadge from '../MethodBadge'
import { formatClock, formatCount, formatMs, formatPercent } from './graphUtils'

/**
 * Building blocks for the detail panels beside each graph: a titled
 * shell with a close button, a stat grid, endpoint links that jump to
 * the API Explorer, operation tables and trace lists.
 */

export function DetailShell({ title, subtitle, onClose, children }) {
  return (
    <section
      aria-label={title}
      className="fade-in flex max-h-full flex-col overflow-hidden rounded-xl border border-line bg-ink-850"
    >
      <div className="flex items-start gap-2 border-b border-line px-4 py-3">
        <div className="min-w-0 flex-1">
          <h2 className="truncate text-sm font-semibold break-all text-white">{title}</h2>
          {subtitle && <p className="mt-0.5 text-xs break-all text-slate-400">{subtitle}</p>}
        </div>
        {onClose && (
          <button
            type="button"
            onClick={onClose}
            aria-label="Close details"
            className="shrink-0 rounded-lg p-1.5 text-slate-300 transition-colors hover:bg-white/10 hover:text-white"
          >
            <X size={16} aria-hidden="true" />
          </button>
        )}
      </div>
      <div className="scrollbar-thin min-h-0 flex-1 overflow-y-auto px-4 py-3">{children}</div>
    </section>
  )
}

/** Requests / errors / error rate / avg / p95 in one tidy grid. */
export function StatGrid({ stats }) {
  const cells = [
    ['Requests', formatCount(stats?.requests)],
    ['Errors', formatCount(stats?.errors)],
    ['Error rate', formatPercent(stats?.errorRate)],
    ['Average', formatMs(stats?.avgMs)],
    ['p95', formatMs(stats?.p95Ms)],
  ]
  return (
    <dl className="grid grid-cols-3 gap-2">
      {cells.map(([label, value]) => (
        <div key={label} className="rounded-lg border border-line bg-ink-900 px-2.5 py-2">
          <dt className="text-xs font-semibold tracking-widest text-slate-400 uppercase">{label}</dt>
          <dd className="mt-0.5 font-mono text-sm font-semibold text-slate-100">{value}</dd>
        </div>
      ))}
    </dl>
  )
}

export function DetailHeading({ children }) {
  return (
    <h3 className="mt-4 mb-2 text-xs font-semibold tracking-widest text-slate-400 uppercase first:mt-0">
      {children}
    </h3>
  )
}

/**
 * Endpoint rows with an "Open in Explorer" action. `inferred` endpoints
 * (guessed from repository links) are labelled as such, never presented
 * as certain.
 */
export function EndpointLinks({ endpoints, onOpenEndpoint, emptyText }) {
  if (!endpoints?.length) {
    return <p className="text-sm text-slate-400">{emptyText ?? 'No endpoints linked.'}</p>
  }
  return (
    <ul className="flex flex-col gap-1.5">
      {endpoints.map((endpoint, index) => (
        <li
          key={`${endpoint.method}-${endpoint.path}-${index}`}
          className="flex flex-wrap items-center gap-2 rounded-lg border border-line bg-ink-900 px-2.5 py-2"
        >
          <MethodBadge method={endpoint.method} />
          <code className="min-w-0 flex-1 font-mono text-sm break-all text-slate-100">
            {endpoint.path}
          </code>
          {endpoint.inferred && (
            <span
              className="rounded-full border border-amber-500/40 bg-amber-500/10 px-2 py-0.5 text-xs font-semibold text-amber-200"
              title="APIScope inferred this link from the repository the endpoint uses — it is a best guess, not a certainty"
            >
              inferred
            </span>
          )}
          {onOpenEndpoint && (
            <button
              type="button"
              onClick={() =>
                onOpenEndpoint({
                  method: endpoint.method,
                  path: endpoint.path,
                  serviceName: endpoint.serviceName ?? undefined,
                })
              }
              className="inline-flex shrink-0 items-center gap-1 rounded-lg border border-line-strong bg-ink-800 px-2 py-1 text-xs font-semibold text-slate-200 transition-colors hover:border-violet-500/50 hover:text-white"
            >
              <ExternalLink size={12} aria-hidden="true" /> Open in Explorer
            </button>
          )}
          {(endpoint.serviceName || endpoint.controller || endpoint.viaRepository) && (
            <p className="w-full text-xs text-slate-400">
              {endpoint.serviceName && <>Service: {endpoint.serviceName}</>}
              {endpoint.serviceName && (endpoint.controller || endpoint.viaRepository) && ' · '}
              {endpoint.controller && <>Controller: {endpoint.controller}</>}
              {endpoint.controller && endpoint.viaRepository && ' · '}
              {endpoint.viaRepository && <>via {endpoint.viaRepository}</>}
            </p>
          )}
        </li>
      ))}
    </ul>
  )
}

/** Operations table: name, requests, errors, average, p95. */
export function OperationsTable({ operations, emptyText }) {
  if (!operations?.length) {
    return <p className="text-sm text-slate-400">{emptyText ?? 'No operations recorded.'}</p>
  }
  return (
    <div className="scrollbar-thin overflow-x-auto rounded-lg border border-line">
      <table className="w-full text-left text-sm">
        <thead>
          <tr className="border-b border-line bg-ink-900 text-xs tracking-widest text-slate-400 uppercase">
            <th className="px-2.5 py-2 font-semibold">Operation</th>
            <th className="px-2.5 py-2 text-right font-semibold">Req</th>
            <th className="px-2.5 py-2 text-right font-semibold">Err</th>
            <th className="px-2.5 py-2 text-right font-semibold">Avg</th>
            <th className="px-2.5 py-2 text-right font-semibold">p95</th>
          </tr>
        </thead>
        <tbody>
          {operations.map((operation, index) => (
            <tr key={`${operation.name}-${index}`} className="border-b border-line last:border-0">
              <td className="max-w-44 truncate px-2.5 py-2 font-mono text-[13px] text-slate-100" title={operation.name}>
                {operation.name}
              </td>
              <td className="px-2.5 py-2 text-right font-mono text-slate-300">
                {formatCount(operation.requests)}
              </td>
              <td
                className={`px-2.5 py-2 text-right font-mono ${
                  operation.errors > 0 ? 'font-semibold text-red-300' : 'text-slate-300'
                }`}
              >
                {formatCount(operation.errors)}
              </td>
              <td className="px-2.5 py-2 text-right font-mono text-slate-300">
                {formatMs(operation.avgMs)}
              </td>
              <td className="px-2.5 py-2 text-right font-mono text-slate-300">
                {formatMs(operation.p95Ms)}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}

/** Recent trace summaries; clicking one opens its waterfall. */
export function TraceSummaryList({ traces, onSelectTrace, selectedTraceId, emptyText }) {
  if (!traces?.length) {
    return <p className="text-sm text-slate-400">{emptyText ?? 'No recent traces.'}</p>
  }
  return (
    <ul className="flex flex-col gap-1.5">
      {traces.map((trace) => {
        const failed = /error|fail/i.test(String(trace.status ?? ''))
        const active = trace.traceId === selectedTraceId
        return (
          <li key={trace.traceId}>
            <button
              type="button"
              onClick={() => onSelectTrace(trace.traceId)}
              aria-current={active ? 'true' : undefined}
              className={`w-full rounded-lg border px-2.5 py-2 text-left transition-colors ${
                active
                  ? 'border-violet-500/50 bg-violet-600/20'
                  : 'border-line bg-ink-900 hover:border-violet-500/40'
              }`}
            >
              <span className="flex flex-wrap items-center gap-x-2 gap-y-0.5">
                <code className="min-w-0 flex-1 truncate font-mono text-[13px] text-slate-100">
                  {trace.operationName || trace.traceId}
                </code>
                <span
                  className={`rounded-full border px-2 py-0.5 text-xs font-semibold ${
                    failed
                      ? 'border-red-500/40 bg-red-500/10 text-red-200'
                      : 'border-emerald-500/40 bg-emerald-500/10 text-emerald-200'
                  }`}
                >
                  {trace.status || 'ok'}
                </span>
              </span>
              <span className="mt-0.5 block font-mono text-xs text-slate-400">
                {formatClock(trace.startEpochMs)} · {formatMs(trace.durationMs)}
                {typeof trace.spanCount === 'number' &&
                  ` · ${trace.spanCount} span${trace.spanCount === 1 ? '' : 's'}`}
                {' · '}
                {String(trace.traceId).slice(0, 12)}…
              </span>
            </button>
          </li>
        )
      })}
    </ul>
  )
}

/** Pretty-printed JSON (or raw text) block for step inputs/outputs. */
export function JsonBlock({ label, value }) {
  if (value == null || value === '' || value === 'null') return null
  let pretty = String(value)
  try {
    pretty = JSON.stringify(typeof value === 'string' ? JSON.parse(value) : value, null, 2)
  } catch {
    // Not JSON — show it exactly as captured.
  }
  return (
    <div className="mt-3">
      <p className="mb-1.5 text-xs font-semibold tracking-widest text-slate-400 uppercase">
        {label}
      </p>
      <pre className="scrollbar-thin max-h-56 overflow-auto rounded-lg border border-line bg-ink-950 px-3 py-2.5 font-mono text-[13px] leading-relaxed whitespace-pre-wrap text-slate-200">
        {pretty}
      </pre>
    </div>
  )
}
