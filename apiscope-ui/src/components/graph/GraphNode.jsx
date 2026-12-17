import { truncateLabel } from './graphUtils'

/**
 * One node in the graph canvas. Shape carries meaning, not just colour:
 * services/beans/endpoints are circles, databases/tables are rounded
 * rectangles, external systems are diamonds. Keyboard users get one
 * canvas tab stop with arrow keys (plus the List view), not one tab
 * stop per node.
 */
export default function GraphNode({
  node,
  x,
  y,
  radius,
  fill,
  selected,
  dimmed,
  searchMatch,
  onPointerDown,
  onSelect,
  onDoubleClick,
}) {
  const shape = node.shape ?? 'circle'
  const opacity = dimmed ? 0.16 : 1
  const stroke = selected ? '#c4b5fd' : searchMatch ? '#facc15' : 'rgba(255,255,255,0.35)'
  const strokeWidth = selected ? 3 : searchMatch ? 2.5 : 1.5

  const handleKeyDown = (event) => {
    if (event.key === 'Enter' || event.key === ' ') {
      event.preventDefault()
      onSelect(node)
    }
  }

  return (
    <g
      transform={`translate(${x}, ${y})`}
      opacity={opacity}
      tabIndex={-1}
      role="button"
      aria-label={node.ariaLabel ?? node.label}
      aria-pressed={selected}
      className="cursor-pointer"
      onPointerDown={(event) => onPointerDown(event, node)}
      onDoubleClick={() => onDoubleClick?.(node)}
      onKeyDown={handleKeyDown}
    >
      <title>{node.ariaLabel ?? node.label}</title>
      {node.pulse && (
        <circle r={radius + 7} fill="none" stroke={fill} strokeWidth={2} className="graph-pulse" />
      )}
      {(selected || searchMatch) && (
        <circle r={radius + 5} fill="none" stroke={stroke} strokeWidth={1} strokeDasharray="4 3" opacity={0.8} />
      )}
      {shape === 'rect' && (
        <rect
          x={-radius * 1.25}
          y={-radius * 0.85}
          width={radius * 2.5}
          height={radius * 1.7}
          rx={6}
          fill={fill}
          fillOpacity={0.88}
          stroke={stroke}
          strokeWidth={strokeWidth}
        />
      )}
      {shape === 'diamond' && (
        <polygon
          points={`0,${-radius * 1.15} ${radius * 1.15},0 0,${radius * 1.15} ${-radius * 1.15},0`}
          fill={fill}
          fillOpacity={0.88}
          stroke={stroke}
          strokeWidth={strokeWidth}
        />
      )}
      {shape === 'circle' && (
        <circle r={radius} fill={fill} fillOpacity={0.9} stroke={stroke} strokeWidth={strokeWidth} />
      )}
      {node.glyph && (
        <text
          textAnchor="middle"
          dominantBaseline="central"
          fontSize={Math.max(12, radius * 0.72)}
          fontWeight="700"
          fill="#ffffff"
          pointerEvents="none"
        >
          {node.glyph}
        </text>
      )}
      {node.stateColor && (
        <circle
          cx={radius * 0.82}
          cy={-radius * 0.82}
          r={5}
          fill={node.stateColor}
          stroke="#0f1117"
          strokeWidth={1.5}
          pointerEvents="none"
        >
          <title>{node.stateLabel ?? node.state}</title>
        </circle>
      )}
      {node.errors > 0 && (
        <g transform={`translate(${-radius * 0.85}, ${-radius * 0.85})`} pointerEvents="none">
          <circle r={10} fill="#ef4444" stroke="#0f1117" strokeWidth={1.5} />
          <text textAnchor="middle" dominantBaseline="central" fontSize={12} fontWeight="700" fill="#fff">
            {node.errors > 99 ? '99+' : node.errors}
          </text>
        </g>
      )}
      <text
        y={radius + 15}
        textAnchor="middle"
        fontSize={12}
        fontWeight="600"
        fill="#e2e8f0"
        stroke="#0f1117"
        strokeWidth={3}
        paintOrder="stroke"
        pointerEvents="none"
      >
        {truncateLabel(node.label, 26)}
      </text>
      {node.sublabel && (
        <text
          y={radius + 29}
          textAnchor="middle"
          fontSize={12}
          fill="#94a3b8"
          stroke="#0f1117"
          strokeWidth={3}
          paintOrder="stroke"
          pointerEvents="none"
        >
          {truncateLabel(node.sublabel, 30)}
        </text>
      )}
    </g>
  )
}
