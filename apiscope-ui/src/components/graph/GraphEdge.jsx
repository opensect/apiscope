/**
 * One edge in the graph canvas: a wide invisible hit-path (easy to click),
 * the visible line (thickness grows with request volume, dashed for
 * inferred/endpoint links), an optional midpoint label, an arrowhead
 * showing direction, and an animated dot travelling along edges that saw
 * traffic recently. Click selects; keyboard users use List view.
 */
export default function GraphEdge({
  edge,
  path,
  pathId,
  midpoint,
  stroke,
  selected,
  dimmed,
  showFlowDot,
  flowDurationSeconds,
  flowDelaySeconds,
  markerId,
  onSelect,
}) {
  const requests = typeof edge.requests === 'number' ? edge.requests : 0
  const width = (selected ? 3 : 1.6) + Math.min(3.4, Math.log10(requests + 1) * 1.1)
  const opacity = dimmed ? 0.1 : selected ? 1 : 0.72

  const handleKeyDown = (event) => {
    if (event.key === 'Enter' || event.key === ' ') {
      event.preventDefault()
      onSelect(edge)
    }
  }

  return (
    <g opacity={opacity}>
      <path id={pathId} d={path} fill="none" stroke="none" />
      <path
        d={path}
        fill="none"
        stroke="transparent"
        strokeWidth={16}
        className="cursor-pointer"
        tabIndex={-1}
        role="button"
        aria-label={edge.ariaLabel ?? `${edge.source} to ${edge.target}`}
        aria-pressed={selected}
        onClick={() => onSelect(edge)}
        onKeyDown={handleKeyDown}
      >
        <title>{edge.ariaLabel ?? `${edge.source} → ${edge.target}`}</title>
      </path>
      <path
        d={path}
        fill="none"
        stroke={selected ? '#c4b5fd' : stroke}
        strokeWidth={width}
        strokeDasharray={edge.dashed ? '6 5' : undefined}
        strokeLinecap="round"
        markerEnd={`url(#${markerId}${selected ? '-selected' : ''})`}
        pointerEvents="none"
      />
      {showFlowDot && !dimmed && (
        <circle r={3.2} fill="#a78bfa" stroke="#0f1117" strokeWidth={0.8} pointerEvents="none">
          <animateMotion
            dur={`${flowDurationSeconds}s`}
            begin={`${flowDelaySeconds}s`}
            repeatCount="indefinite"
          >
            <mpath href={`#${pathId}`} />
          </animateMotion>
        </circle>
      )}
      {edge.label && (
        <text
          x={midpoint.x}
          y={midpoint.y - 5}
          textAnchor="middle"
          fontSize={12}
          fill="#cbd5e1"
          stroke="#0f1117"
          strokeWidth={3}
          paintOrder="stroke"
          pointerEvents="none"
        >
          {edge.label}
        </text>
      )}
    </g>
  )
}
