/**
 * Colour legend overlay for the canvas. When a heat mode is on it shows
 * the green→amber→red scale instead of the kind/layer colours, because
 * that is what the node colours then mean.
 */
export default function GraphLegend({ items = [], heatMode = 'off' }) {
  if (heatMode !== 'off') {
    return (
      <div className="pointer-events-none absolute bottom-3 left-3 rounded-lg border border-line bg-ink-900/85 px-3 py-2">
        <p className="text-xs font-semibold tracking-widest text-slate-400 uppercase">
          {heatMode === 'errors' ? 'Error rate' : 'Average latency'}
        </p>
        <div
          className="mt-1.5 h-2 w-36 rounded-full"
          style={{
            background: 'linear-gradient(to right, rgb(16,185,129), rgb(245,158,11), rgb(239,68,68))',
          }}
          aria-hidden="true"
        />
        <p className="mt-1 flex w-36 justify-between font-mono text-xs text-slate-400">
          <span>{heatMode === 'errors' ? '0%' : '≤50ms'}</span>
          <span>{heatMode === 'errors' ? '10%' : '500ms'}</span>
          <span>{heatMode === 'errors' ? '25%+' : '2s+'}</span>
        </p>
      </div>
    )
  }

  if (items.length === 0) return null
  return (
    <ul
      aria-label="Legend"
      className="pointer-events-none absolute bottom-3 left-3 flex max-w-[70%] flex-wrap gap-x-3 gap-y-1 rounded-lg border border-line bg-ink-900/85 px-3 py-2"
    >
      {items.map((item) => (
        <li key={item.label} className="flex items-center gap-1.5 text-xs text-slate-300">
          <span
            className={`h-2.5 w-2.5 shrink-0 border border-white/30 ${
              item.shape === 'rect' ? 'rounded-[3px]' : item.shape === 'diamond' ? 'rotate-45' : 'rounded-full'
            }`}
            style={{ backgroundColor: item.color }}
            aria-hidden="true"
          />
          {item.label}
        </li>
      ))}
    </ul>
  )
}
