import { AlertTriangle, Database } from 'lucide-react'
import { formatMs, truncateLabel } from './graphUtils'

const LAYER_BG = {
  CONTROLLER: 'bg-violet-500',
  SERVICE: 'bg-blue-500',
  REPOSITORY: 'bg-amber-500',
  COMPONENT: 'bg-slate-400',
  SQL: 'bg-emerald-500',
}

function shortClass(className) {
  if (!className) return 'Unknown'
  const parts = String(className).split('.')
  return parts[parts.length - 1]
}

/**
 * The request as a node-graph chain: controller → service → repository,
 * with SQL queries branching off the step that ran them. The newest step
 * pulses while the trace is running; replay dims steps past the scrubber.
 * Every node is a real button, so the chain is keyboard accessible.
 */
export default function FlowChain({ steps, replayCount, running, selectedId, onSelect }) {
  return (
    <ol aria-label="Request flow chain" className="flex flex-col">
      {steps.map((step, index) => {
        const id = `step-${step.stepIndex ?? index}`
        const active = index < replayCount
        const isLatest = running && index === steps.length - 1
        const failed = step.status === 'ERROR'
        const colorClass = failed ? 'bg-red-500' : (LAYER_BG[step.layer] ?? LAYER_BG.COMPONENT)
        const sqlQueries = step.sqlQueries ?? []
        return (
          <li key={id} className="relative flex gap-3 pb-3">
            {/* Connector to the next step */}
            {index < steps.length - 1 && (
              <span
                aria-hidden="true"
                className={`absolute top-12 left-[23px] h-[calc(100%-2.5rem)] w-0.5 ${
                  index + 1 < replayCount ? 'bg-violet-500/70' : 'bg-line-strong'
                }`}
              />
            )}
            <button
              type="button"
              onClick={() => onSelect({ type: 'step', id, step, index })}
              aria-current={selectedId === id ? 'true' : undefined}
              aria-label={`Step ${index + 1}: ${step.layer ?? ''} ${shortClass(step.className)}.${step.methodName ?? ''}, ${formatMs(step.durationMs)}${failed ? ', failed' : ''}`}
              className={`relative z-10 flex min-w-0 flex-1 items-center gap-3 rounded-xl border px-3 py-2.5 text-left transition-all sm:max-w-md ${
                selectedId === id
                  ? 'border-violet-500/60 bg-violet-600/20'
                  : failed
                    ? 'border-red-500/50 bg-red-500/5 hover:border-red-400/70'
                    : 'border-line bg-ink-850 hover:border-violet-500/40'
              } ${active ? 'opacity-100' : 'opacity-35'}`}
            >
              <span className="relative shrink-0">
                {isLatest && (
                  <span
                    aria-hidden="true"
                    className={`absolute inset-0 animate-ping rounded-full opacity-40 ${colorClass}`}
                  />
                )}
                <span
                  className={`relative flex h-9 w-9 items-center justify-center rounded-full border-2 border-white/35 text-sm font-bold text-white ${colorClass}`}
                >
                  {index + 1}
                </span>
              </span>
              <span className="min-w-0 flex-1">
                <code className="block truncate font-mono text-sm text-slate-100">
                  {shortClass(step.className)}
                  <span className="text-slate-400">.</span>
                  {step.methodName}()
                </code>
                <span className="mt-0.5 flex flex-wrap items-center gap-2 text-xs text-slate-400">
                  <span className="font-semibold tracking-widest uppercase">{step.layer}</span>
                  <span className="font-mono">{formatMs(step.durationMs)}</span>
                  {failed && (
                    <span className="inline-flex items-center gap-1 font-semibold text-red-300">
                      <AlertTriangle size={12} aria-hidden="true" /> Error
                    </span>
                  )}
                  {isLatest && <span className="font-semibold text-violet-300">running…</span>}
                </span>
              </span>
            </button>

            {sqlQueries.length > 0 && (
              <div className="relative hidden min-w-0 flex-1 flex-col justify-center gap-1.5 py-1 md:flex">
                {sqlQueries.map((sql, sqlIndex) => {
                  const sqlId = `${id}-sql-${sqlIndex}`
                  return (
                    <div key={sqlId} className="flex items-center gap-2">
                      <span aria-hidden="true" className="h-px w-6 shrink-0 bg-emerald-500/50" />
                      <button
                        type="button"
                        onClick={() => onSelect({ type: 'sql', id: sqlId, step, sql, sqlIndex, index })}
                        aria-current={selectedId === sqlId ? 'true' : undefined}
                        aria-label={`SQL query ${sqlIndex + 1} from step ${index + 1}: ${truncateLabel(sql, 60)}`}
                        className={`flex min-w-0 items-center gap-2 rounded-lg border px-2.5 py-1.5 text-left transition-all ${
                          selectedId === sqlId
                            ? 'border-emerald-400/60 bg-emerald-500/15'
                            : 'border-emerald-500/30 bg-emerald-500/5 hover:border-emerald-400/50'
                        } ${active ? 'opacity-100' : 'opacity-35'}`}
                      >
                        <Database size={13} className="shrink-0 text-emerald-300" aria-hidden="true" />
                        <code className="truncate font-mono text-xs text-emerald-100">
                          {truncateLabel(String(sql).replace(/\s+/g, ' '), 64)}
                        </code>
                      </button>
                    </div>
                  )
                })}
              </div>
            )}
          </li>
        )
      })}
    </ol>
  )
}
