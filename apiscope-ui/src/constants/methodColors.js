/**
 * Tailwind colour tokens for HTTP method badges — one palette everywhere.
 * The 700 shades keep white badge text readable (contrast) on dark surfaces.
 */
export const METHOD_COLORS = {
  GET: { bg: 'bg-emerald-700', text: 'text-white' },
  POST: { bg: 'bg-blue-700', text: 'text-white' },
  PUT: { bg: 'bg-amber-700', text: 'text-white' },
  PATCH: { bg: 'bg-orange-700', text: 'text-white' },
  DELETE: { bg: 'bg-red-700', text: 'text-white' },
  HEAD: { bg: 'bg-slate-600', text: 'text-white' },
  OPTIONS: { bg: 'bg-slate-600', text: 'text-white' },
}

/** Colour token for a method, defaulting to a neutral slate. */
export const methodColor = (method) =>
  METHOD_COLORS[method?.toUpperCase()] ?? { bg: 'bg-slate-600', text: 'text-white' }
