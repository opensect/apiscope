/**
 * Keyboard/screen-reader friendly alternative to the canvas: the same
 * nodes and edges as selectable table rows. Toggled from the canvas
 * toolbar ("List view"); selection behaves exactly like clicking.
 */
export default function GraphListFallback({
  nodes,
  edges,
  nodeById,
  selectedId,
  selectedEdgeId,
  searchMatches,
  onSelectNode,
  onSelectEdge,
}) {
  const rowClass = (active, match) =>
    `flex w-full flex-wrap items-center gap-x-3 gap-y-0.5 rounded-lg border px-3 py-2 text-left transition-colors ${
      active
        ? 'border-violet-500/50 bg-violet-600/20'
        : match
          ? 'border-yellow-400/50 bg-yellow-400/5 hover:bg-white/5'
          : 'border-line bg-ink-900 hover:border-violet-500/40'
    }`

  return (
    <div className="scrollbar-thin grid h-full gap-4 overflow-y-auto p-4 md:grid-cols-2">
      <section aria-label="Nodes list">
        <h3 className="mb-2 text-xs font-semibold tracking-widest text-slate-400 uppercase">
          Nodes ({nodes.length})
        </h3>
        {nodes.length === 0 ? (
          <p className="text-sm text-slate-400">No nodes to show.</p>
        ) : (
          <ul className="flex flex-col gap-1.5">
            {nodes.map((node) => (
              <li key={node.id}>
                <button
                  type="button"
                  onClick={() => onSelectNode(node)}
                  aria-current={node.id === selectedId ? 'true' : undefined}
                  className={rowClass(node.id === selectedId, searchMatches?.has(node.id))}
                >
                  <span
                    className="h-3 w-3 shrink-0 rounded-full border border-white/30"
                    style={{ backgroundColor: node.color ?? '#94a3b8' }}
                    aria-hidden="true"
                  />
                  <span className="min-w-0 flex-1">
                    <span className="block truncate text-sm font-semibold text-slate-100">
                      {node.label}
                    </span>
                    {(node.sublabel || node.meta) && (
                      <span className="block truncate text-xs text-slate-400">
                        {node.meta ?? node.sublabel}
                      </span>
                    )}
                  </span>
                </button>
              </li>
            ))}
          </ul>
        )}
      </section>

      <section aria-label="Edges list">
        <h3 className="mb-2 text-xs font-semibold tracking-widest text-slate-400 uppercase">
          Connections ({edges.length})
        </h3>
        {edges.length === 0 ? (
          <p className="text-sm text-slate-400">No connections to show.</p>
        ) : (
          <ul className="flex flex-col gap-1.5">
            {edges.map((edge) => (
              <li key={edge.id}>
                <button
                  type="button"
                  onClick={() => onSelectEdge(edge)}
                  aria-current={edge.id === selectedEdgeId ? 'true' : undefined}
                  className={rowClass(edge.id === selectedEdgeId, false)}
                >
                  <span className="min-w-0 flex-1">
                    <span className="block truncate text-sm font-semibold text-slate-100">
                      {nodeById.get(edge.source)?.label ?? edge.source}
                      {' → '}
                      {nodeById.get(edge.target)?.label ?? edge.target}
                    </span>
                    {(edge.meta || edge.label) && (
                      <span className="block truncate text-xs text-slate-400">
                        {edge.meta ?? edge.label}
                      </span>
                    )}
                  </span>
                </button>
              </li>
            ))}
          </ul>
        )}
      </section>
    </div>
  )
}
