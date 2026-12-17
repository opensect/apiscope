import { useEffect, useId, useRef, useState } from 'react'
import { Bot, ChevronDown, ChevronUp, Play } from 'lucide-react'
import MethodBadge from './MethodBadge'
import EndpointBadges from './EndpointBadges'
import EndpointMeta from './EndpointMeta'
import TryItPanel from './TryItPanel'
import MetricsBadges from './MetricsBadges'
import { buildEndpointAiPrompt } from '../constants/messages'
import { endpointService, isLocalEndpoint } from '../utils/serviceName'

/**
 * One endpoint: method + path + metadata badges + metrics in the summary
 * row; expanding shows where it lives in code, its inputs/outputs, and the
 * Try It / Ask AI actions. `highlighted` (arriving from a chat source
 * chip) expands the row, rings it, and scrolls it into view.
 */
export default function EndpointRow({ endpoint, onAskAI, token, highlighted = false, localServiceName, active = true }) {
  const local = isLocalEndpoint(endpoint, localServiceName)
  const [expanded, setExpanded] = useState(false)
  const [tryItOpen, setTryItOpen] = useState(false)
  const detailId = useId()
  const rootRef = useRef(null)

  useEffect(() => {
    if (highlighted) {
      setExpanded(true)
      rootRef.current?.scrollIntoView({ behavior: 'smooth', block: 'center' })
    }
  }, [highlighted])

  return (
    <div
      ref={rootRef}
      className={`overflow-hidden rounded-xl border transition-colors ${
        highlighted
          ? 'border-violet-400 bg-ink-800 ring-2 ring-violet-500/50'
          : expanded
            ? 'border-violet-500/40 bg-ink-800'
            : 'border-line bg-ink-850 hover:border-line-strong hover:bg-ink-800/70'
      }`}
    >
      <button
        type="button"
        onClick={() => setExpanded((value) => !value)}
        aria-expanded={expanded}
        aria-controls={detailId}
        className="flex w-full flex-wrap items-center gap-x-3 gap-y-2 px-4 py-3 text-left"
      >
        <MethodBadge method={endpoint.httpMethod} />
        <code className="min-w-0 flex-1 font-mono text-sm break-all text-slate-100">
          {endpoint.path}
        </code>
        <EndpointBadges endpoint={endpoint} showService />
        {local && <MetricsBadges path={endpoint.path} method={endpoint.httpMethod} active={active} />}
        {endpoint.description && (
          <span className="hidden max-w-xs truncate text-sm text-slate-400 xl:block">
            {endpoint.description}
          </span>
        )}
        <span
          className={`flex h-7 w-7 shrink-0 items-center justify-center rounded-lg ${
            expanded ? 'bg-violet-600/25 text-violet-200' : 'text-slate-400'
          }`}
          aria-hidden="true"
        >
          {expanded ? <ChevronUp size={16} /> : <ChevronDown size={16} />}
        </span>
      </button>

      {expanded && (
        <div id={detailId} className="border-t border-line px-4 pb-4">
          <dl className="mt-3 grid grid-cols-1 gap-3 sm:grid-cols-2">
            <div>
              <dt className="text-xs font-semibold tracking-widest text-slate-400 uppercase">
                Controller
              </dt>
              <dd className="mt-0.5 font-mono text-sm break-all text-slate-200">
                {endpoint.controllerName || 'Unknown'}
              </dd>
            </div>
            <div>
              <dt className="text-xs font-semibold tracking-widest text-slate-400 uppercase">
                Handler method
              </dt>
              <dd className="mt-0.5 font-mono text-sm break-all text-slate-200">
                {endpoint.methodName ? `${endpoint.methodName}()` : 'Unknown'}
              </dd>
            </div>
            {endpoint.serviceName && (
              <div>
                <dt className="text-xs font-semibold tracking-widest text-slate-400 uppercase">
                  Service
                </dt>
                <dd className="mt-0.5 font-mono text-sm break-all text-slate-200">
                  {endpoint.serviceName}
                </dd>
              </div>
            )}
          </dl>

          {endpoint.description && (
            <p className="mt-3 rounded-lg border border-line bg-ink-900 px-3 py-2.5 text-sm leading-relaxed text-slate-200">
              {endpoint.description}
            </p>
          )}
          {endpoint.deprecated && (
            <p className="mt-3 text-sm font-medium text-amber-200">
              This endpoint is deprecated — prefer its replacement if one exists.
            </p>
          )}
          {endpoint.authRequired && (
            <p className="mt-3 text-sm font-medium text-sky-200">
              Authentication is required — set a bearer token above before
              trying it.
            </p>
          )}

          <EndpointMeta endpoint={endpoint} />

          <div className="mt-4 flex flex-wrap items-center gap-2">
            <button
              type="button"
              disabled={!local}
              title={
                local
                  ? undefined
                  : `Try It calls this app itself, so it is disabled for ${endpointService(endpoint, localServiceName)} endpoints`
              }
              onClick={() => setTryItOpen((value) => !value)}
              aria-expanded={tryItOpen}
              className={`inline-flex items-center gap-2 rounded-lg px-3.5 py-2 text-sm font-semibold transition-colors disabled:cursor-not-allowed disabled:opacity-50 ${
                tryItOpen
                  ? 'bg-violet-600 text-white hover:bg-violet-500'
                  : 'border border-violet-500/50 bg-violet-600/10 text-violet-200 hover:bg-violet-600/25'
              }`}
            >
              <Play size={14} aria-hidden="true" />
              {tryItOpen ? 'Close Try It' : 'Try it out'}
            </button>
            <button
              type="button"
              onClick={() => onAskAI(buildEndpointAiPrompt(endpoint.httpMethod, endpoint.path))}
              className="inline-flex items-center gap-2 rounded-lg border border-line-strong bg-ink-800 px-3.5 py-2 text-sm font-semibold text-slate-200 transition-colors hover:border-violet-500/50 hover:text-white"
            >
              <Bot size={14} aria-hidden="true" />
              Ask AI about this endpoint
            </button>
          </div>

          {tryItOpen && local && <TryItPanel endpoint={endpoint} token={token} />}
          {!local && (
            <p className="mt-3 text-sm text-slate-400">
              Peer endpoint from {endpointService(endpoint, localServiceName)} —
              browsing, chat and mock data work here; Try It is disabled because
              it would call this app, not the peer service.
            </p>
          )}
        </div>
      )}
    </div>
  )
}
