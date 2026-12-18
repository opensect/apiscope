import { useMemo, useState } from 'react'
import { MousePointerClick, Network, RefreshCw, SearchX } from 'lucide-react'
import { Notice, SecondaryButton, StatePanel } from '../Notice'
import { useEndpoints } from '../../hooks/useEndpoints'
import { useStatus } from '../../hooks/useStatus'
import { DEFAULT_WINDOW_OPTIONS, useTopology } from '../../hooks/graph/useTopology'
import { useNow } from '../../hooks/graph/useNow'
import GraphCanvas from './GraphCanvas'
import FullscreenRegion from './FullscreenRegion'
import { GraphSearch, SegmentedControl, WindowSelector } from './GraphControls'
import { GraphErrorNotice, GraphErrorPanel, GraphLoading, GraphWarnings } from './GraphStates'
import TopologyNodeDetail from './TopologyNodeDetail'
import TopologyEdgeDetail from './TopologyEdgeDetail'
import EndpointNodeDetail from './EndpointNodeDetail'
import TraceViewer from './TraceViewer'
import {
  formatAgo, formatCount, formatMs, formatPercent, formatWindow, kindColor,
} from './graphUtils'
import { LIMITS } from '../../constants/config'
import { endpointKey } from '../../utils/endpointKey'

const LEGEND = [
  { label: 'Service', color: kindColor('service') },
  { label: 'Database', color: kindColor('database'), shape: 'rect' },
  { label: 'External', color: kindColor('external'), shape: 'diamond' },
  { label: 'Endpoint', color: kindColor('endpoint') },
]

function stateColor(state) {
  // Backend states: active (traffic in window), configured (known peer,
  // no traffic), idle (seen before, quiet now).
  const value = String(state ?? '').toLowerCase()
  if (value === 'active') return '#10b981'
  if (value === 'configured') return '#38bdf8'
  if (value === 'idle') return '#94a3b8'
  if (['reachable', 'healthy', 'up', 'ok'].includes(value)) return '#10b981'
  if (['stale', 'degraded', 'pending', 'unknown'].includes(value)) return '#f59e0b'
  if (['unreachable', 'down', 'error', 'failed'].includes(value)) return '#ef4444'
  return null
}

/**
 * Topology tab: live service graph from recorded traces. Window picker,
 * heat colouring, search, expandable endpoint sub-nodes, node/edge
 * detail panels with recent traces, and honest empty/error/stale states.
 */
export default function TopologyTab({ active = true, onOpenEndpoint }) {
  const {
    windowMinutes,
    setWindowMinutes,
    data,
    dataKey,
    loading,
    refreshing,
    error,
    reload,
  } = useTopology(active)
  const { endpoints, error: endpointsError, reload: reloadEndpoints } = useEndpoints()
  const { status: appStatus } = useStatus()
  const now = useNow(5000, active)

  const [search, setSearch] = useState('')
  const [heatMode, setHeatMode] = useState('off')
  const [expanded, setExpanded] = useState(() => new Set())
  const [selection, setSelection] = useState(null) // { type: 'node'|'edge', id }
  const [selectedTraceId, setSelectedTraceId] = useState(null)

  const localService = data?.localService ?? appStatus?.localServiceName ?? null

  const endpointsByService = useMemo(() => {
    const map = new Map()
    for (const endpoint of endpoints) {
      const key = endpoint.serviceName || localService || 'Local service'
      if (!map.has(key)) map.set(key, [])
      map.get(key).push(endpoint)
    }
    return map
  }, [endpoints, localService])

  const endpointsForNode = (node) =>
    endpointsByService.get(node.id) ??
    endpointsByService.get(node.label) ??
    (node.local && localService ? endpointsByService.get(localService) : undefined) ??
    []

  const canvasNodes = useMemo(() => {
    if (!data) return []
    const nodes = data.nodes.map((rawNode) => {
      // Backend nodes carry no `local` flag; derive it from the local
      // service name (topology payload or status).
      const node = {
        ...rawNode,
        local:
          rawNode.local ??
          (localService != null &&
            (rawNode.id === localService || rawNode.label === localService)),
      }
      return {
      id: node.id,
      label: node.label ?? node.id,
      sublabel: `${formatCount(node.requests)} req · ${formatPercent(node.errorRate)} err · ${formatMs(node.avgMs)}`,
      meta: `${node.kind ?? 'node'} · ${formatCount(node.requests)} requests · ${formatPercent(node.errorRate)} errors · avg ${formatMs(node.avgMs)} · p95 ${formatMs(node.p95Ms)}`,
      kind: node.kind,
      shape: node.kind === 'database' ? 'rect' : node.kind === 'external' ? 'diamond' : 'circle',
      color: kindColor(node.kind),
      radius: 17 + Math.min(13, Math.log10((node.requests ?? 0) + 1) * 5),
      glyph: (node.label ?? node.id ?? '?').slice(0, 1).toUpperCase(),
      errors: node.errors ?? 0,
      errorRate: node.errorRate,
      avgMs: node.avgMs,
      state: node.state,
      stateColor: stateColor(node.state),
      stateLabel: node.state ? `State: ${node.state}` : null,
      ariaLabel: `${node.label ?? node.id}, ${node.kind ?? 'node'}, ${formatCount(node.requests)} requests, ${formatPercent(node.errorRate)} errors, average ${formatMs(node.avgMs)}`,
      data: node,
      }
    })
    for (const node of data.nodes) {
      if (!expanded.has(node.id)) continue
      for (const endpoint of endpointsForNode(node).slice(
        0,
        LIMITS.maxExpandedEndpointNodes,
      )) {
        nodes.push({
          id: `endpoint:${node.id}:${endpointKey(endpoint)}`,
          label: `${endpoint.httpMethod} ${endpoint.path}`,
          sublabel: endpoint.controllerName ?? null,
          meta: `endpoint of ${node.label ?? node.id}`,
          kind: 'endpoint',
          shape: 'circle',
          color: kindColor('endpoint'),
          radius: 11,
          glyph: (endpoint.httpMethod ?? '?').slice(0, 1),
          anchorId: node.id,
          ariaLabel: `Endpoint ${endpoint.httpMethod} ${endpoint.path} of ${node.label ?? node.id}`,
          data: { endpoint, serviceNode: node },
        })
      }
    }
    return nodes
    // endpointsForNode reads endpointsByService/localService, both covered.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [data, expanded, endpointsByService, localService])

  const canvasEdges = useMemo(() => {
    if (!data) return []
    const edges = data.edges.map((edge) => ({
      id: edge.id ?? `${edge.source}->${edge.target}:${edge.kind ?? 'http'}`,
      source: edge.source,
      target: edge.target,
      kind: edge.kind,
      dashed: edge.kind === 'db',
      requests: edge.requests,
      errorRate: edge.errorRate,
      avgMs: edge.avgMs,
      lastSeenEpochMs: edge.lastSeenEpochMs,
      meta: `${edge.kind === 'db' ? 'database' : 'HTTP'} · ${formatCount(edge.requests)} requests · ${formatPercent(edge.errorRate)} errors · avg ${formatMs(edge.avgMs)}`,
      ariaLabel: `Connection from ${edge.source} to ${edge.target}, ${formatCount(edge.requests)} requests, ${formatPercent(edge.errorRate)} errors`,
      data: edge,
    }))
    for (const node of data.nodes) {
      if (!expanded.has(node.id)) continue
      for (const endpoint of endpointsForNode(node).slice(
        0,
        LIMITS.maxExpandedEndpointNodes,
      )) {
        edges.push({
          id: `endpoint-edge:${node.id}:${endpointKey(endpoint)}`,
          source: node.id,
          target: `endpoint:${node.id}:${endpointKey(endpoint)}`,
          kind: 'endpoint',
          dashed: true,
          meta: 'endpoint of this service',
          ariaLabel: `${node.label ?? node.id} exposes ${endpoint.httpMethod} ${endpoint.path}`,
          data: null,
        })
      }
    }
    return edges
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [data, expanded, endpointsByService, localService])

  const selectedCanvasNode =
    selection?.type === 'node' ? canvasNodes.find((node) => node.id === selection.id) : null
  const selectedRawNode =
    selectedCanvasNode && selectedCanvasNode.kind !== 'endpoint' ? selectedCanvasNode.data : null
  const selectedEdge =
    selection?.type === 'edge'
      ? canvasEdges.find((edge) => edge.id === selection.id && edge.data)
      : null
  const peerFor = (node) =>
    appStatus?.peers?.peers?.find((peer) => peer.label === node.id || peer.label === node.label) ??
    null

  const toggleExpand = (nodeId) =>
    setExpanded((previous) => {
      const next = new Set(previous)
      if (next.has(nodeId)) next.delete(nodeId)
      else next.add(nodeId)
      return next
    })

  const handleSelectNode = (node) => setSelection({ type: 'node', id: node.id })
  const handleSelectEdge = (edge) => {
    if (edge.data) setSelection({ type: 'edge', id: edge.id })
    else setSelection({ type: 'node', id: edge.target })
  }

  const windowOptions = data?.windowOptionsMinutes ?? DEFAULT_WINDOW_OPTIONS
  const dataWindowMinutes =
    dataKey?.startsWith('topology:') ? Number(dataKey.split(':')[1]) : null
  const showingOtherWindow =
    data != null && dataWindowMinutes != null && dataWindowMinutes !== windowMinutes
  const cappedExpanded = [...expanded].some(
    (nodeId) =>
      endpointsByService.get(nodeId)?.length > LIMITS.maxExpandedEndpointNodes ||
      data?.nodes.some(
        (node) =>
          node.id === nodeId &&
          endpointsForNode(node).length > LIMITS.maxExpandedEndpointNodes,
      ),
  )
  const refreshSeconds = data?.refreshSeconds
  const stale =
    data?.generatedAtEpochMs &&
    refreshSeconds &&
    now - data.generatedAtEpochMs > Math.max(30_000, refreshSeconds * 2500)
  const noTraffic =
    data && data.nodes.length > 0 && data.nodes.every((node) => !(node.requests > 0))

  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-wrap items-center gap-3">
        <WindowSelector options={windowOptions} value={windowMinutes} onChange={setWindowMinutes} />
        <SegmentedControl
          label="Heat"
          value={heatMode}
          onChange={setHeatMode}
          options={[
            { value: 'off', label: 'Off' },
            { value: 'errors', label: 'Errors' },
            { value: 'latency', label: 'Latency' },
          ]}
        />
        <GraphSearch
          label="topology-search"
          value={search}
          onChange={setSearch}
          placeholder="Search services…"
        />
        <div className="ml-auto flex items-center gap-2">
          {data?.generatedAtEpochMs && (
            <p className="text-xs text-slate-400" role="status">
              Updated {formatAgo(data.generatedAtEpochMs, now)}
              {refreshSeconds ? ` · auto-refresh every ${refreshSeconds}s` : ''}
              {refreshing ? ' · refreshing…' : ''}
            </p>
          )}
          <SecondaryButton onClick={reload} disabled={loading || refreshing}>
            <RefreshCw size={14} className={refreshing ? 'animate-spin' : ''} aria-hidden="true" />
            Refresh
          </SecondaryButton>
        </div>
      </div>

      {loading && !data && <GraphLoading label="Loading the service topology…" />}
      {error && !data && (
        <GraphErrorPanel error={error} what="load the service topology" onRetry={reload} resource="traffic" />
      )}
      {error && data && (
        <GraphErrorNotice error={error} what="refresh the service topology" onRetry={reload} resource="traffic" />
      )}
      {showingOtherWindow && (
        <Notice tone="info" title={loading || refreshing ? 'Loading the new time window…' : 'Showing the previous time window'}>
          <p>
            The graph below still shows the {formatWindow(dataWindowMinutes)}{' '}
            window
            {error
              ? ` because the ${formatWindow(windowMinutes)} window failed to load.`
              : ` while the ${formatWindow(windowMinutes)} window loads.`}
          </p>
        </Notice>
      )}
      {cappedExpanded && (
        <Notice tone="warning" title="Endpoint expansion is capped">
          <p>
            Only the first {LIMITS.maxExpandedEndpointNodes} endpoints per
            expanded service are drawn, so the graph stays readable. The
            API Explorer lists every endpoint.
          </p>
        </Notice>
      )}
      {data && <GraphWarnings warnings={data.warnings} truncated={data.truncated} />}
      {stale && !error && (
        <Notice tone="warning" title="This topology may be stale">
          <p>
            The last update was {formatAgo(data.generatedAtEpochMs, now)}. Auto-refresh pauses
            while this browser tab is hidden; it catches up when you come back, or press Refresh.
          </p>
        </Notice>
      )}
      {endpointsError && (
        <Notice
          tone="warning"
          title="Endpoint list could not be loaded"
          actions={
            <SecondaryButton onClick={reloadEndpoints}>
              <RefreshCw size={14} aria-hidden="true" /> Try again
            </SecondaryButton>
          }
        >
          <p>
            The topology still works, but expanding a service into its endpoint nodes is
            unavailable until the endpoint list loads.
          </p>
        </Notice>
      )}

      {data && data.nodes.length === 0 && (
        <StatePanel icon={SearchX} title="No traffic recorded yet">
          <p>
            APIScope has not seen any traced requests in this window, so there is nothing to
            draw. Generate some traffic — call one of your endpoints from the API Explorer
            (“Try it out”), from API Testing, or with curl — then come back here. If requests
            still do not appear, check that distributed tracing is enabled in your app and try
            a wider time window.
          </p>
        </StatePanel>
      )}

      {data && data.nodes.length > 0 && (
        <>
          {noTraffic && (
            <Notice tone="info" icon={Network} title="No requests in this window yet">
              <p>
                The services below are known to APIScope but recorded no traffic in the selected
                window. Call an endpoint (API Explorer → “Try it out”, or curl your app) and the
                connections will light up here.
              </p>
            </Notice>
          )}
          <FullscreenRegion label="Service topology">
            {({ isFullscreen }) => (
              <>
          <div
              className={`grid items-start gap-4 xl:grid-cols-[minmax(0,1fr)_370px] ${
                isFullscreen ? 'min-h-0 flex-1' : ''
              }`}
            >
            <GraphCanvas
              heightClass={isFullscreen ? 'h-[calc(100dvh-8.5rem)] min-h-[420px]' : 'h-[540px]'}
              active={active}
              nodes={canvasNodes}
              edges={canvasEdges}
              selectedId={selection?.type === 'node' ? selection.id : null}
              selectedEdgeId={selection?.type === 'edge' ? selection.id : null}
              onSelectNode={handleSelectNode}
              onSelectEdge={handleSelectEdge}
              onBackgroundClick={() => setSelection(null)}
              onNodeDoubleClick={(node) => {
                if (node.kind !== 'endpoint') toggleExpand(node.id)
              }}
              searchQuery={search}
              heatMode={heatMode}
              legendItems={LEGEND}
              ariaLabel="Service topology graph"
              showFlowDots
              nowEpochMs={data.generatedAtEpochMs ?? now}
              recentWindowMs={Math.max(30_000, (refreshSeconds ?? 15) * 4000)}
            />
            <div
              className={`min-w-0 ${
                isFullscreen ? 'xl:h-[calc(100dvh-8.5rem)]' : ''
              }`}
            >
              {selectedRawNode ? (
                <TopologyNodeDetail
                  node={selectedRawNode}
                  windowMinutes={windowMinutes}
                  peer={peerFor(selectedRawNode)}
                  endpointCount={endpointsForNode(selectedRawNode).length}
                  expanded={expanded.has(selectedRawNode.id)}
                  onToggleExpand={() => toggleExpand(selectedRawNode.id)}
                  onSelectTrace={setSelectedTraceId}
                  selectedTraceId={selectedTraceId}
                  onClose={() => setSelection(null)}
                />
              ) : selectedCanvasNode?.kind === 'endpoint' ? (
                <EndpointNodeDetail
                  endpoint={selectedCanvasNode.data.endpoint}
                  serviceLabel={
                    selectedCanvasNode.data.serviceNode.label ??
                    selectedCanvasNode.data.serviceNode.id
                  }
                  onOpenEndpoint={onOpenEndpoint}
                  onClose={() => setSelection(null)}
                />
              ) : selectedEdge ? (
                <TopologyEdgeDetail
                  edge={selectedEdge.data}
                  sourceLabel={
                    data.nodes.find((node) => node.id === selectedEdge.source)?.label ??
                    selectedEdge.source
                  }
                  targetLabel={
                    data.nodes.find((node) => node.id === selectedEdge.target)?.label ??
                    selectedEdge.target
                  }
                  windowMinutes={windowMinutes}
                  onSelectTrace={setSelectedTraceId}
                  selectedTraceId={selectedTraceId}
                  onClose={() => setSelection(null)}
                />
              ) : (
                <StatePanel icon={MousePointerClick} title="Select a service or connection">
                  <p>
                    Click a node to see its operations and recent traces, or a connection to see
                    what travelled along it. Double-click a service (or use “Show endpoints” in
                    its panel) to expand it into endpoint nodes. Selecting a node highlights
                    everything upstream and downstream of it.
                  </p>
                </StatePanel>
              )}
            </div>
          </div>
          <TraceViewer traceId={selectedTraceId} onClose={() => setSelectedTraceId(null)} />
              </>
            )}
          </FullscreenRegion>
        </>
      )}
    </div>
  )
}
