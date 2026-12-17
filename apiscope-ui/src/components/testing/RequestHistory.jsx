import { History, Trash2 } from 'lucide-react'
import MethodBadge from '../MethodBadge'

/**
 * This session's sent requests (newest first). Clicking one reloads its
 * inputs into the form — it never re-sends automatically. Kept in memory
 * only; gone when the page reloads.
 */
export default function RequestHistory({ history, onRestore, onClear, disabled = false }) {
  return (
    <section
      aria-label="Request history for this session"
      className="overflow-hidden rounded-xl border border-line bg-ink-850"
    >
      <div className="flex items-center gap-2 border-b border-line bg-ink-900 px-4 py-3">
        <History size={15} className="text-violet-300" aria-hidden="true" />
        <h2 className="flex-1 text-sm font-semibold text-white">Session history</h2>
        {history.length > 0 && (
          <button
            type="button"
            disabled={disabled}
            onClick={onClear}
            className="inline-flex items-center gap-1 rounded-lg px-2 py-1 text-xs font-semibold text-slate-300 transition-colors hover:bg-white/10 hover:text-red-300"
          >
            <Trash2 size={13} aria-hidden="true" /> Clear
          </button>
        )}
      </div>

      {history.length === 0 ? (
        <p className="px-4 py-4 text-sm leading-relaxed text-slate-400">
          Requests you send in this session will appear here. Click one to
          reload its inputs into the form. Secret-looking values are never
          kept in history.
        </p>
      ) : (
        <ul className="scrollbar-thin max-h-72 overflow-y-auto p-2">
          {history.map((entry) => (
            <li key={entry.id}>
              <button
                type="button"
                disabled={disabled}
                onClick={() => onRestore(entry)}
                title="Reload this request's inputs into the form (does not send)"
                className="flex w-full items-center gap-2.5 rounded-lg px-2.5 py-2 text-left transition-colors hover:bg-white/5"
              >
                <MethodBadge method={entry.httpMethod} />
                <span className="min-w-0 flex-1">
                  <code className="block truncate font-mono text-sm text-slate-100">
                    {entry.path}
                  </code>
                  <span className="block text-xs text-slate-400">
                    {entry.time.toLocaleTimeString([], {
                      hour: '2-digit', minute: '2-digit', second: '2-digit',
                    })}
                  </span>
                </span>
                <span
                  className={`shrink-0 rounded-md border px-2 py-0.5 font-mono text-xs font-bold ${
                    entry.status == null
                      ? 'border-red-500/40 bg-red-500/10 text-red-200'
                      : entry.status < 300
                        ? 'border-emerald-500/40 bg-emerald-500/10 text-emerald-200'
                        : entry.status < 500
                          ? 'border-amber-500/40 bg-amber-500/10 text-amber-200'
                          : 'border-red-500/40 bg-red-500/10 text-red-200'
                  }`}
                >
                  {entry.status ?? 'Failed'}
                </span>
              </button>
            </li>
          ))}
        </ul>
      )}
    </section>
  )
}
