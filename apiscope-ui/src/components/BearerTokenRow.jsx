import { useId, useState } from 'react'
import { KeyRound, X } from 'lucide-react'

/**
 * Bearer-token row shared by API Explorer, Flow Tracer and API Testing.
 * The token lives in shared in-memory state only (TokenContext) — never in
 * browser storage — so it is cleared on page reload. It is sent as the
 * Authorization header on Try It / trace / test requests.
 */
export default function BearerTokenRow({ token, onTokenChange }) {
  const [expanded, setExpanded] = useState(false)
  const inputId = useId()

  return (
    <div className="flex flex-wrap items-center gap-2">
      <button
        type="button"
        onClick={() => setExpanded((value) => !value)}
        aria-expanded={expanded}
        className={`inline-flex items-center gap-2 rounded-lg border px-3 py-2 text-sm font-semibold transition-colors ${
          token
            ? 'border-emerald-500/50 bg-emerald-500/10 text-emerald-200'
            : 'border-line-strong bg-ink-800 text-slate-300 hover:border-violet-500/50 hover:text-white'
        }`}
      >
        <KeyRound size={15} aria-hidden="true" />
        {token ? 'Bearer token set' : 'Set bearer token'}
      </button>

      {expanded && (
        <div className="flex min-w-64 flex-1 items-center gap-2">
          <label htmlFor={inputId} className="sr-only">
            Bearer token for secured endpoints
          </label>
          <input
            id={inputId}
            type="password"
            autoComplete="off"
            value={token}
            onChange={(event) => onTokenChange(event.target.value)}
            placeholder="Paste JWT / bearer token — kept in memory only, cleared on reload"
            className="min-w-0 flex-1 rounded-lg border border-line-strong bg-ink-800 px-3 py-2 font-mono text-sm text-emerald-200 placeholder:font-sans placeholder:text-slate-400 focus:border-emerald-500/60"
          />
          {token && (
            <button
              type="button"
              onClick={() => onTokenChange('')}
              className="inline-flex shrink-0 items-center gap-1 rounded-lg px-2 py-2 text-sm font-medium text-slate-300 transition-colors hover:bg-white/10 hover:text-red-300"
            >
              <X size={14} aria-hidden="true" /> Clear
            </button>
          )}
        </div>
      )}
      {expanded && (
        <p className="w-full text-xs text-slate-400">
          Sent as the Authorization header when you use “Try it out”, Flow
          Tracer or API Testing. Kept in memory only and cleared on page
          reload — it is never saved to browser storage.
        </p>
      )}
    </div>
  )
}
