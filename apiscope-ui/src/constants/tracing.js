/**
 * Distributed-tracing display constants: span-kind labels and bar colours.
 * Kind values come from the backend; unknown kinds degrade to "internal"
 * styling with the raw kind shown as text.
 */
export const SPAN_KINDS = {
  server: { label: 'Server', barClass: 'fill-violet-500', textClass: 'text-violet-200' },
  client: { label: 'Client', barClass: 'fill-sky-500', textClass: 'text-sky-200' },
  db: { label: 'Database', barClass: 'fill-emerald-500', textClass: 'text-emerald-200' },
  internal: { label: 'Internal', barClass: 'fill-slate-400', textClass: 'text-slate-200' },
}

export const spanKind = (kind) => SPAN_KINDS[kind] ?? SPAN_KINDS.internal

/** "842 ms" / "1.24 s" — plain, consistent duration text. */
export function formatDurationMs(ms) {
  if (typeof ms !== 'number' || !Number.isFinite(ms)) return 'unknown'
  if (ms < 1000) return `${Math.round(ms)} ms`
  return `${(ms / 1000).toFixed(2)} s`
}
