import { useCallback, useEffect, useId, useLayoutEffect, useMemo, useRef, useState } from 'react'
import {
  forceCenter,
  forceCollide,
  forceLink,
  forceManyBody,
  forceSimulation,
  forceX,
  forceY,
} from 'd3-force'
import { Crosshair, List, Maximize, Minus, Plus } from 'lucide-react'
import GraphNode from './GraphNode'
import GraphEdge from './GraphEdge'
import GraphLegend from './GraphLegend'
import GraphListFallback from './GraphListFallback'
import { edgeCurves, edgeMidpoint, edgePath, heatColor, matchesSearch, pathHighlightSet } from './graphUtils'

const MIN_ZOOM = 0.25
const MAX_ZOOM = 3

function nodeRadius(node) {
  return node.radius ?? (node.kind === 'endpoint' ? 11 : 20)
}

/**
 * Reusable force-directed graph canvas (custom SVG + d3-force).
 *
 * Nodes: { id, label, sublabel, meta, kind, layer, shape, color, radius,
 *          glyph, errors, errorRate, avgMs, stateColor, stateLabel,
 *          pulse, anchorId, ariaLabel, data }
 * Edges: { id, source, target, label, meta, dashed, requests, errorRate,
 *          avgMs, lastSeenEpochMs, ariaLabel, data }
 *
 * Interactions: drag nodes, Ctrl/Cmd+scroll to zoom toward the cursor
 * (plain scroll scrolls the page), drag the background to pan,
 * zoom/reset buttons, click to select a node or edge, one keyboard tab
 * stop (arrow keys move between nodes, Enter selects; List view is the
 * full keyboard/screen-reader alternative), search highlighting with
 * jump-to-match, upstream/downstream
 * path highlighting around the selected node (the rest dims), optional
 * heat colouring, animated flow dots on recently-active edges, and a
 * list/table fallback for keyboard and screen-reader users.
 *
 * Layout only restarts when the set of node/edge ids changes, so live
 * refreshes update colours/labels without the graph jumping around.
 */
export default function GraphCanvas({
  active = true,
  nodes,
  edges,
  selectedId = null,
  selectedEdgeId = null,
  onSelectNode,
  onSelectEdge,
  onBackgroundClick,
  onNodeDoubleClick,
  searchQuery = '',
  heatMode = 'off',
  legendItems = [],
  ariaLabel = 'Graph',
  focusRequest = null,
  showFlowDots = false,
  nowEpochMs = null,
  recentWindowMs = 60_000,
  heightClass = 'h-[540px]',
}) {
  const containerRef = useRef(null)
  const svgRef = useRef(null)
  const simRef = useRef(null)
  const simNodesRef = useRef(new Map())
  const viewRef = useRef({ x: 0, y: 0, k: 1 })
  const sizeRef = useRef({ width: 900, height: 540 })
  const jumpIndexRef = useRef(0)
  const dragCleanupRef = useRef(null)
  const activeRef = useRef(active)
  useLayoutEffect(() => {
    activeRef.current = active
  }, [active])
  const suppressClickUntilRef = useRef(0)
  const [keyboardIndex, setKeyboardIndex] = useState(0)
  const [size, setSize] = useState({ width: 900, height: 540 })
  const [positions, setPositions] = useState({})
  const [view, setViewState] = useState(viewRef.current)
  const [listMode, setListMode] = useState(false)
  const [reducedMotion] = useState(
    () => typeof window !== 'undefined' && window.matchMedia('(prefers-reduced-motion: reduce)').matches,
  )
  const uid = useId().replace(/[^a-zA-Z0-9]/g, '')
  const markerId = `graph-arrow-${uid}`

  const setView = useCallback((next) => {
    viewRef.current = next
    setViewState(next)
  }, [])

  const nodeById = useMemo(() => new Map(nodes.map((node) => [node.id, node])), [nodes])
  const validEdges = useMemo(
    () => edges.filter((edge) => nodeById.has(edge.source) && nodeById.has(edge.target)),
    [edges, nodeById],
  )
  const curves = useMemo(() => edgeCurves(validEdges), [validEdges])
  const highlight = useMemo(() => pathHighlightSet(selectedId, validEdges), [selectedId, validEdges])
  const searchMatches = useMemo(() => {
    const matches = new Set()
    if (searchQuery.trim()) {
      for (const node of nodes) if (matchesSearch(node, searchQuery)) matches.add(node.id)
    }
    return matches
  }, [nodes, searchQuery])

  // Measure the container (keeps the last real size while a tab is hidden).
  useEffect(() => {
    const element = containerRef.current
    if (!element) return undefined
    const observer = new ResizeObserver((entries) => {
      const rect = entries[0]?.contentRect
      if (rect && rect.width > 40 && rect.height > 40) {
        const next = { width: rect.width, height: rect.height }
        sizeRef.current = next
        setSize(next)
      }
    })
    observer.observe(element)
    return () => observer.disconnect()
  }, [])

  const signature = useMemo(
    () =>
      `${nodes.map((node) => node.id).join('|')}::${validEdges
        .map((edge) => `${edge.id}:${edge.source}>${edge.target}`)
        .join('|')}`,
    [nodes, validEdges],
  )
  const layoutRef = useRef({ nodes, edges: validEdges })
  useLayoutEffect(() => {
    layoutRef.current = { nodes, edges: validEdges }
  })

  // (Re)build the simulation only when the id set changes.
  useEffect(() => {
    const { nodes: layoutNodes, edges: layoutEdges } = layoutRef.current
    const { width, height } = sizeRef.current
    const previous = simNodesRef.current
    const simNodes = layoutNodes.map((node, index) => {
      const old = previous.get(node.id)
      if (old) return { ...old, radius: nodeRadius(node) }
      const anchor = node.anchorId ? previous.get(node.anchorId) : null
      const angle = (index / Math.max(1, layoutNodes.length)) * Math.PI * 2
      const ring = Math.min(width, height) / 3.2
      return {
        id: node.id,
        radius: nodeRadius(node),
        x: anchor ? anchor.x + Math.cos(angle) * 90 : width / 2 + Math.cos(angle) * ring,
        y: anchor ? anchor.y + Math.sin(angle) * 90 : height / 2 + Math.sin(angle) * ring,
      }
    })
    simNodesRef.current = new Map(simNodes.map((node) => [node.id, node]))
    const simEdges = layoutEdges.map((edge) => ({
      source: edge.source,
      target: edge.target,
      kind: edge.kind,
    }))

    let raf = null
    const publish = () => {
      if (raf != null) return
      raf = requestAnimationFrame(() => {
        raf = null
        const next = {}
        for (const node of simNodes) next[node.id] = { x: node.x, y: node.y }
        setPositions(next)
      })
    }
    publish()

    const simulation = forceSimulation(simNodes)
      .force(
        'link',
        forceLink(simEdges)
          .id((node) => node.id)
          .distance((edge) => (edge.kind === 'endpoint' ? 85 : 145))
          .strength(0.35),
      )
      .force('charge', forceManyBody().strength(simNodes.length > 60 ? -170 : -330))
      .force('center', forceCenter(width / 2, height / 2))
      .force('collide', forceCollide((node) => node.radius + 17))
      .force('x', forceX(width / 2).strength(0.045))
      .force('y', forceY(height / 2).strength(0.045))
      .alpha(previous.size > 0 ? 0.55 : 1)
      .on('tick', publish)
    simRef.current = simulation
    // A (re)built layout must not run while the view/tab is hidden;
    // the active effect below resumes it when it becomes visible.
    if (!activeRef.current || document.hidden) simulation.stop()
    return () => {
      simulation.stop()
      if (raf != null) cancelAnimationFrame(raf)
    }
  }, [signature])

  // Keep the layout centred when the container is resized. Forces are
  // updated even while hidden, but the simulation is only restarted
  // when it is actually visible.
  useEffect(() => {
    const simulation = simRef.current
    if (!simulation) return
    simulation.force('center', forceCenter(size.width / 2, size.height / 2))
    simulation.force('x', forceX(size.width / 2).strength(0.045))
    simulation.force('y', forceY(size.height / 2).strength(0.045))
    if (activeRef.current && !document.hidden) {
      simulation.alpha(Math.max(simulation.alpha(), 0.25)).restart()
    }
  }, [size])

  // Pause the simulation while the view or the browser tab is hidden;
  // resume gently when it becomes visible again.
  useEffect(() => {
    const applyVisibility = () => {
      const simulation = simRef.current
      if (!simulation) return
      if (!active || document.hidden) simulation.stop()
      else simulation.alphaTarget(0).restart()
    }
    applyVisibility()
    document.addEventListener('visibilitychange', applyVisibility)
    return () =>
      document.removeEventListener('visibilitychange', applyVisibility)
  }, [active])

  // Any in-progress drag is torn down on unmount / list-mode switch, so
  // a node can never stay pinned with the simulation running forever.
  useEffect(
    () => () => {
      dragCleanupRef.current?.()
      dragCleanupRef.current = null
    },
    [listMode],
  )

  const centerOn = useCallback(
    (nodeId, zoom = null) => {
      const position = simNodesRef.current.get(nodeId)
      if (!position) return
      const k = zoom ?? Math.max(viewRef.current.k, 1)
      setView({
        k,
        x: sizeRef.current.width / 2 - position.x * k,
        y: sizeRef.current.height / 2 - position.y * k,
      })
    },
    [setView],
  )

  // External focus requests (e.g. clicking a dependency in a detail panel).
  const focusNonce = focusRequest?.nonce
  const focusId = focusRequest?.id
  useEffect(() => {
    if (focusId) centerOn(focusId)
  }, [focusId, focusNonce, centerOn])

  const zoomBy = useCallback(
    (factor) => {
      const current = viewRef.current
      const k = Math.min(MAX_ZOOM, Math.max(MIN_ZOOM, current.k * factor))
      const cx = sizeRef.current.width / 2
      const cy = sizeRef.current.height / 2
      setView({
        k,
        x: cx - ((cx - current.x) / current.k) * k,
        y: cy - ((cy - current.y) / current.k) * k,
      })
    },
    [setView],
  )

  const resetView = useCallback(() => {
    // View only: resetting the camera must not reheat the layout.
    setView({ x: 0, y: 0, k: 1 })
  }, [setView])

  const jumpToMatch = useCallback(() => {
    const matches = [...searchMatches]
    if (matches.length === 0) return
    const id = matches[jumpIndexRef.current % matches.length]
    jumpIndexRef.current += 1
    centerOn(id, Math.max(viewRef.current.k, 1.15))
    const node = nodeById.get(id)
    if (node) onSelectNode?.(node)
  }, [searchMatches, centerOn, nodeById, onSelectNode])

  // Reset jump-to-match whenever the search text changes.
  useEffect(() => {
    jumpIndexRef.current = 0
  }, [searchQuery])

  // Ctrl/Cmd+wheel zooms toward the cursor; plain wheel scrolls the
  // page (native listener so we can preventDefault only when zooming).
  useEffect(() => {
    const svg = svgRef.current
    if (!svg || listMode) return undefined
    const onWheel = (event) => {
      if (!event.ctrlKey && !event.metaKey) return
      event.preventDefault()
      const rect = svg.getBoundingClientRect()
      const pointerX = event.clientX - rect.left
      const pointerY = event.clientY - rect.top
      const current = viewRef.current
      const factor = Math.exp(-event.deltaY * 0.0012)
      const k = Math.min(MAX_ZOOM, Math.max(MIN_ZOOM, current.k * factor))
      setView({
        k,
        x: pointerX - ((pointerX - current.x) / current.k) * k,
        y: pointerY - ((pointerY - current.y) / current.k) * k,
      })
    }
    svg.addEventListener('wheel', onWheel, { passive: false })
    return () => svg.removeEventListener('wheel', onWheel)
  }, [listMode, setView])

  const toGraphCoords = useCallback((clientX, clientY) => {
    const rect = svgRef.current?.getBoundingClientRect()
    const current = viewRef.current
    return {
      x: ((clientX - (rect?.left ?? 0)) - current.x) / current.k,
      y: ((clientY - (rect?.top ?? 0)) - current.y) / current.k,
    }
  }, [])

  const handleNodePointerDown = useCallback(
    (event, node) => {
      event.stopPropagation()
      const simNode = simNodesRef.current.get(node.id)
      if (!simNode) return
      const start = { x: event.clientX, y: event.clientY }
      let moved = false
      const onMove = (moveEvent) => {
        if (Math.hypot(moveEvent.clientX - start.x, moveEvent.clientY - start.y) > 4) moved = true
        if (!moved) return
        const point = toGraphCoords(moveEvent.clientX, moveEvent.clientY)
        simNode.fx = point.x
        simNode.fy = point.y
        if (activeRef.current && !document.hidden) {
          simRef.current?.alphaTarget(0.3).restart()
        }
      }
      const cleanup = () => {
        window.removeEventListener('pointermove', onMove)
        window.removeEventListener('pointerup', onUp)
        window.removeEventListener('pointercancel', onCancel)
        simNode.fx = null
        simNode.fy = null
        simRef.current?.alphaTarget(0)
        if (dragCleanupRef.current === cleanup) dragCleanupRef.current = null
      }
      const onUp = () => {
        cleanup()
        if (moved) suppressClickUntilRef.current = Date.now() + 250
        else onSelectNode?.(node)
      }
      const onCancel = () => cleanup()
      dragCleanupRef.current = cleanup
      window.addEventListener('pointermove', onMove)
      window.addEventListener('pointerup', onUp)
      window.addEventListener('pointercancel', onCancel)
    },
    [onSelectNode, toGraphCoords],
  )

  const handleBackgroundPointerDown = useCallback(
    (event) => {
      const start = { x: event.clientX, y: event.clientY }
      const startView = viewRef.current
      let moved = false
      const onMove = (moveEvent) => {
        const dx = moveEvent.clientX - start.x
        const dy = moveEvent.clientY - start.y
        if (Math.hypot(dx, dy) > 4) moved = true
        if (moved) setView({ ...startView, x: startView.x + dx, y: startView.y + dy })
      }
      const cleanup = () => {
        window.removeEventListener('pointermove', onMove)
        window.removeEventListener('pointerup', onUp)
        window.removeEventListener('pointercancel', onCancel)
        if (dragCleanupRef.current === cleanup) dragCleanupRef.current = null
      }
      const onUp = () => {
        cleanup()
        // A pan drag must not also fire the click that follows it
        // (edge/background selection) when the pointer is released.
        if (moved) suppressClickUntilRef.current = Date.now() + 250
        else onBackgroundClick?.()
      }
      const onCancel = () => cleanup()
      dragCleanupRef.current = cleanup
      window.addEventListener('pointermove', onMove)
      window.addEventListener('pointerup', onUp)
      window.addEventListener('pointercancel', onCancel)
    },
    [onBackgroundClick, setView],
  )

  const now = nowEpochMs ?? Date.now()
  const toolbarButton =
    'inline-flex items-center gap-1.5 rounded-lg border border-line-strong bg-ink-900/90 px-2.5 py-1.5 text-xs font-semibold text-slate-200 transition-colors hover:border-violet-500/50 hover:text-white'

  return (
    <div
      ref={containerRef}
      className={`relative w-full overflow-hidden rounded-xl border border-line bg-ink-850 ${heightClass}`}
    >
      <div className="absolute top-3 right-3 z-10 flex flex-wrap justify-end gap-1.5">
        {searchMatches.size > 0 && !listMode && (
          <button type="button" onClick={jumpToMatch} className={toolbarButton}>
            <Crosshair size={13} aria-hidden="true" />
            Jump to match ({searchMatches.size})
          </button>
        )}
        {!listMode && (
          <>
            <button type="button" onClick={() => zoomBy(1.25)} aria-label="Zoom in" className={toolbarButton}>
              <Plus size={13} aria-hidden="true" />
            </button>
            <button type="button" onClick={() => zoomBy(0.8)} aria-label="Zoom out" className={toolbarButton}>
              <Minus size={13} aria-hidden="true" />
            </button>
            <button type="button" onClick={resetView} className={toolbarButton}>
              <Maximize size={13} aria-hidden="true" /> Reset view
            </button>
          </>
        )}
        <button
          type="button"
          onClick={() => setListMode((value) => !value)}
          aria-pressed={listMode}
          className={toolbarButton}
        >
          <List size={13} aria-hidden="true" /> {listMode ? 'Graph view' : 'List view'}
        </button>
      </div>

      {listMode ? (
        <GraphListFallback
          nodes={nodes}
          edges={validEdges}
          nodeById={nodeById}
          selectedId={selectedId}
          selectedEdgeId={selectedEdgeId}
          searchMatches={searchMatches}
          onSelectNode={(node) => onSelectNode?.(node)}
          onSelectEdge={(edge) => onSelectEdge?.(edge)}
        />
      ) : (
        <svg
          ref={svgRef}
          width={size.width}
          height={size.height}
          role="group"
          tabIndex={0}
          aria-label={`${ariaLabel}. Use arrow keys to move between nodes, Enter to select. Switch to List view for a table of nodes and connections.`}
          className="block touch-none select-none"
          onPointerDown={handleBackgroundPointerDown}
          onKeyDown={(event) => {
            if (nodes.length === 0) return
            const move = (delta) => {
              event.preventDefault()
              const next =
                (keyboardIndex + delta + nodes.length) % nodes.length
              setKeyboardIndex(next)
              centerOn(nodes[next].id)
              onSelectNode?.(nodes[next])
            }
            if (event.key === 'ArrowRight' || event.key === 'ArrowDown') move(1)
            else if (event.key === 'ArrowLeft' || event.key === 'ArrowUp') move(-1)
            else if (event.key === 'Home') {
              event.preventDefault()
              setKeyboardIndex(0)
              centerOn(nodes[0].id)
              onSelectNode?.(nodes[0])
            } else if (event.key === 'Enter' || event.key === ' ') {
              event.preventDefault()
              const node = nodes[Math.min(keyboardIndex, nodes.length - 1)]
              if (node) onSelectNode?.(node)
            }
          }}
        >
          <defs>
            <marker id={markerId} viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse">
              <path d="M 0 0 L 10 5 L 0 10 z" fill="#94a3b8" />
            </marker>
            <marker id={`${markerId}-selected`} viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse">
              <path d="M 0 0 L 10 5 L 0 10 z" fill="#c4b5fd" />
            </marker>
          </defs>
          <g transform={`translate(${view.x}, ${view.y}) scale(${view.k})`}>
            {validEdges.map((edge, index) => {
              const sourcePos = positions[edge.source]
              const targetPos = positions[edge.target]
              if (!sourcePos || !targetPos) return null
              const sourceNode = nodeById.get(edge.source)
              const targetNode = nodeById.get(edge.target)
              const selfLoop = edge.source === edge.target
              // Trim the line at both node borders so arrowheads show.
              const dx = targetPos.x - sourcePos.x
              const dy = targetPos.y - sourcePos.y
              const length = Math.hypot(dx, dy) || 1
              const trimSource = selfLoop ? 0 : Math.min(nodeRadius(sourceNode) + 2, length / 3)
              const trimTarget = selfLoop ? 0 : Math.min(nodeRadius(targetNode) + 6, length / 3)
              const start = {
                x: sourcePos.x + (dx / length) * trimSource,
                y: sourcePos.y + (dy / length) * trimSource,
              }
              const end = {
                x: targetPos.x - (dx / length) * trimTarget,
                y: targetPos.y - (dy / length) * trimTarget,
              }
              const curve = curves.get(edge.id) ?? 0
              const dimmed =
                highlight != null && !(highlight.has(edge.source) && highlight.has(edge.target))
              const recent =
                typeof edge.lastSeenEpochMs === 'number' &&
                now - edge.lastSeenEpochMs <= recentWindowMs &&
                edge.lastSeenEpochMs <= now + recentWindowMs
              return (
                <GraphEdge
                  key={edge.id}
                  edge={edge}
                  path={edgePath(start, end, curve)}
                  pathId={`graph-edge-${uid}-${index}`}
                  midpoint={edgeMidpoint(sourcePos, targetPos, curve)}
                  stroke={heatColor(heatMode, edge) ?? '#64748b'}
                  selected={edge.id === selectedEdgeId}
                  dimmed={dimmed}
                  showFlowDot={showFlowDots && recent && !reducedMotion}
                  flowDurationSeconds={Math.max(1.1, 3.2 - Math.log10((edge.requests ?? 0) + 1))}
                  flowDelaySeconds={-(index % 5) * 0.45}
                  markerId={markerId}
                  onSelect={(selected) => {
                    if (Date.now() < suppressClickUntilRef.current) return
                    onSelectEdge?.(selected)
                  }}
                />
              )
            })}
            {nodes.map((node) => {
              const position = positions[node.id]
              if (!position) return null
              return (
                <GraphNode
                  key={node.id}
                  node={node}
                  x={position.x}
                  y={position.y}
                  radius={nodeRadius(node)}
                  fill={heatColor(heatMode, node) ?? node.color ?? '#94a3b8'}
                  selected={node.id === selectedId}
                  dimmed={highlight != null && !highlight.has(node.id)}
                  searchMatch={searchMatches.has(node.id)}
                  onPointerDown={handleNodePointerDown}
                  onSelect={(selected) => onSelectNode?.(selected)}
                  onDoubleClick={onNodeDoubleClick}
                />
              )
            })}
          </g>
        </svg>
      )}

      {!listMode && <GraphLegend items={legendItems} heatMode={heatMode} />}
      {!listMode && (
        <p className="pointer-events-none absolute right-3 bottom-3 hidden rounded-lg border border-line bg-ink-900/85 px-2.5 py-1.5 text-xs text-slate-400 lg:block">
          Drag nodes · Ctrl/⌘+scroll to zoom · drag background to pan · click to inspect
        </p>
      )}
    </div>
  )
}
