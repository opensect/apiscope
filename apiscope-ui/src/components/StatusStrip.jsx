import {
  AlertTriangle, Binary, Bot, CheckCircle2, Database, HardDrive, Layers,
  Loader2, Network, RefreshCw, Server, WifiOff, XCircle,
} from 'lucide-react'
import { useStatus } from '../hooks/useStatus'
import { formatTimestamp } from '../utils/errors'
import { describeProvider, missingApiKey, providerLabel } from '../constants/providers'
import ViewModelsButton from './models/ViewModelsButton'
import StatusItem from './StatusItem'
import PeerProtectionStatus from './PeerProtectionStatus'
import { LIMITS } from '../constants/config'

/**
 * Persistent system-status strip, visible in every view. Driven by the
 * single StatusProvider poller (LIMITS.statusPollMs + on window focus). Each item is
 * icon + plain-English label + value — never colour alone — and a failed
 * status check reads "Backend: Unreachable", never a fake "Connected".
 * Items wrap onto multiple lines on narrow screens instead of overflowing.
 */

function indexItem(status) {
  const { state, indexedDocuments, reindexInProgress, lastIndexedAt } = status.index
  const docs = indexedDocuments == null ? '' : ` · ${indexedDocuments} doc${indexedDocuments === 1 ? '' : 's'}`
  const lastIndexed = formatTimestamp(lastIndexedAt)
  const title = lastIndexed ? `Last indexed ${lastIndexed}` : undefined

  if (reindexInProgress || state === 'indexing') {
    return { icon: Loader2, spin: true, tone: 'warn', value: `Indexing…${docs}`, title }
  }
  switch (state) {
    case 'ready':
      return { icon: CheckCircle2, tone: 'ok', value: `Ready${docs}`, title }
    case 'failed':
      return { icon: XCircle, tone: 'bad', value: `Failed${docs}`, title }
    case 'empty':
      return { icon: AlertTriangle, tone: 'warn', value: 'Empty — nothing indexed yet', title }
    default:
      return { icon: XCircle, tone: 'bad', value: 'Unavailable', title }
  }
}

/** Chat / Embeddings item: "Groq · llama-3.3-70b-versatile", etc. */
function providerItem(config, purpose) {
  if (config.configured === null) {
    return {
      tone: 'neutral',
      value: 'Unknown',
      title: `This backend does not report its ${purpose} provider (older APIScope version)`,
    }
  }
  if (missingApiKey(config)) {
    return {
      tone: 'bad',
      value: `${providerLabel(config.provider)} — API key missing`,
      title: `${providerLabel(config.provider)} is selected for ${purpose} but no API key is set`,
    }
  }
  if (!config.configured) {
    return {
      tone: 'bad',
      value: describeProvider(config),
      title:
        purpose === 'chat'
          ? 'AI Chat cannot answer until a chat provider is configured'
          : 'Endpoints cannot be indexed until an embedding provider is configured',
    }
  }
  return { tone: 'ok', value: describeProvider(config) }
}

export default function StatusStrip() {
  const { phase, status, stale, error, lastCheckedAt, refreshing, refresh } = useStatus()

  const checkedTime = lastCheckedAt
    ? lastCheckedAt.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' })
    : null

  let items
  let detail = null

  if (phase === 'loading') {
    items = (
      <>
        <StatusItem icon={Loader2} spin label="Backend" value="Checking…" />
        <StatusItem icon={Layers} label="Endpoints scanned" value="…" />
        <StatusItem icon={Database} label="Knowledge index" value="Checking…" />
        <StatusItem icon={Bot} label="Chat" value="Checking…" />
        <StatusItem icon={Binary} label="Embeddings" value="Checking…" />
      </>
    )
  } else if (phase === 'unreachable' || !status) {
    items = (
      <>
        <StatusItem icon={WifiOff} tone="bad" label="Backend" value="Unreachable" />
        <StatusItem icon={Layers} label="Endpoints scanned" value="Unknown" />
        <StatusItem icon={Database} label="Knowledge index" value="Unknown" />
        <StatusItem icon={Bot} label="Chat" value="Unknown" />
        <StatusItem icon={Binary} label="Embeddings" value="Unknown" />
      </>
    )
    detail =
      `The status check failed${error?.status ? ` (HTTP ${error.status})` : ''}: ` +
      `${error?.message ?? 'no response from the backend.'} ` +
      `Make sure your Spring Boot app is running. Retrying automatically every ${LIMITS.statusPollMs / 1000} seconds.`
  } else {
    const index = indexItem(status)
    items = (
      <>
        <StatusItem
          icon={Server}
          tone={stale ? 'warn' : 'ok'}
          label="Backend"
          value={stale ? 'Connected (stale)' : 'Connected'}
          title={
            stale
              ? 'The last status check failed; showing the last known status'
              : undefined
          }
        />
        <StatusItem
          icon={Layers}
          tone={status.endpointsScanned > 0 ? 'ok' : 'warn'}
          label="Endpoints scanned"
          value={status.endpointsScanned ?? 'Unknown'}
          title={
            status.endpointsScanned === 0
              ? 'The scanner found no REST endpoints in this app'
              : undefined
          }
        />
        <StatusItem icon={Database} label="Knowledge index" {...index} />
        <StatusItem icon={Bot} label="Chat" {...providerItem(status.llm, 'chat')} />
        <StatusItem
          icon={Binary}
          label="Embeddings"
          {...providerItem(status.embedding, 'embeddings')}
        />
        {status.tracing && (
          <StatusItem
            icon={Network}
            tone={status.tracing.enabled ? 'ok' : 'neutral'}
            label="Tracing"
            value={
              status.tracing.enabled
                ? `On${status.tracing.serviceName ? ` · ${status.tracing.serviceName}` : ''}${
                    status.tracing.peerCount != null
                      ? ` · ${status.tracing.peerCount} peer${status.tracing.peerCount === 1 ? '' : 's'}`
                      : ''
                  }`
                : 'Off'
            }
            title={
              status.tracing.enabled
                ? 'Distributed tracing is on — view waterfalls in Flow Tracer'
                : 'Distributed tracing is off in this app'
            }
          />
        )}
        <PeerProtectionStatus status={status} />
        <StatusItem
          icon={HardDrive}
          tone={status.vectorStore.configured ? 'ok' : 'bad'}
          label="Vector store"
          value={status.vectorStore.configured ? 'Configured' : 'Not configured'}
          title={
            status.vectorStore.configured
              ? undefined
              : 'Without a vector store, endpoints cannot be indexed for AI Chat'
          }
        />
      </>
    )
    if (stale) {
      detail =
        `The last status check failed${error?.status ? ` (HTTP ${error.status})` : ''}: ` +
        `${error?.message ?? 'no response from the backend.'} ` +
        'Showing the last known status — it may be out of date. ' +
        `Retrying automatically every ${LIMITS.statusPollMs / 1000} seconds.`
    } else if (status.index.state === 'failed' && status.index.lastError) {
      detail = `Indexing failed: ${status.index.lastError}`
    } else if (status.index.state === 'unavailable' && !status.vectorStore.configured) {
      detail =
        'The knowledge index is unavailable because no vector store is configured, ' +
        'so AI Chat has no endpoint knowledge to answer from.'
    }
  }

  return (
    <section
      aria-label="System status"
      className="shrink-0 border-b border-line bg-ink-850 px-4 py-2.5 sm:px-6"
    >
      <div className="flex flex-wrap items-center gap-2">
        <span className="text-xs font-semibold tracking-wide text-slate-400 uppercase">
          Status
        </span>
        {items}
        <span className="ml-auto inline-flex flex-wrap items-center gap-2">
          {phase === 'ready' && status && <ViewModelsButton status={status} />}
          {checkedTime && (
            <span className="hidden text-xs text-slate-400 lg:inline">
              Checked {checkedTime}
            </span>
          )}
          <button
            type="button"
            onClick={refresh}
            disabled={refreshing}
            aria-label="Refresh system status now"
            title={`Refresh system status now (also refreshes automatically every ${LIMITS.statusPollMs / 1000} seconds)`}
            className="inline-flex items-center gap-1.5 rounded-full border border-line-strong bg-ink-800 px-3 py-1.5 text-xs font-semibold text-slate-200 transition-colors hover:border-violet-500/50 hover:text-white disabled:opacity-60 sm:text-sm"
          >
            <RefreshCw size={14} className={refreshing ? 'animate-spin' : ''} aria-hidden="true" />
            Refresh
          </button>
        </span>
      </div>
      {detail && (
        <p role="alert" className="mt-2 flex items-start gap-2 text-sm text-red-200">
          <AlertTriangle size={15} className="mt-0.5 shrink-0" aria-hidden="true" />
          <span className="min-w-0 break-words">{detail}</span>
        </p>
      )}
    </section>
  )
}
