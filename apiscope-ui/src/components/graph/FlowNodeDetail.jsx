import CopyButton from '../CopyButton'
import { DetailHeading, DetailShell, JsonBlock } from './DetailPanel'
import { formatMs } from './graphUtils'

/**
 * Detail for a clicked flow node: a step's inputs, outputs, duration,
 * SQL and error — or one SQL query on its own.
 */
export default function FlowNodeDetail({ selection, onClose }) {
  if (!selection) return null
  const { step } = selection

  if (selection.type === 'sql') {
    return (
      <DetailShell
        title={`SQL query ${selection.sqlIndex + 1}`}
        subtitle={`Ran during step ${selection.index + 1} · ${step.className}.${step.methodName}()`}
        onClose={onClose}
      >
        <div className="overflow-hidden rounded-lg border border-emerald-500/30">
          <div className="flex items-center justify-between border-b border-line bg-ink-950 px-3 py-1">
            <span className="font-mono text-xs text-slate-400">sql</span>
            <CopyButton text={selection.sql} />
          </div>
          <pre className="scrollbar-thin max-h-72 overflow-auto bg-ink-950 px-3 py-2.5 font-mono text-[13px] leading-relaxed whitespace-pre-wrap text-emerald-100">
            {selection.sql}
          </pre>
        </div>
      </DetailShell>
    )
  }

  const failed = step.status === 'ERROR'
  const sqlQueries = step.sqlQueries ?? []
  return (
    <DetailShell
      title={`${step.className}.${step.methodName}()`}
      subtitle={`Step ${selection.index + 1} · ${step.layer ?? 'component'} · ${formatMs(step.durationMs)}${failed ? ' · failed' : ''}`}
      onClose={onClose}
    >
      {failed && (
        <>
          <DetailHeading>Error thrown by this method</DetailHeading>
          <pre className="scrollbar-thin max-h-72 overflow-auto rounded-lg border border-red-500/30 bg-ink-950 px-3 py-2.5 font-mono text-[13px] leading-relaxed whitespace-pre-wrap text-red-200">
            {step.errorMessage || '(no error message was captured)'}
          </pre>
        </>
      )}
      <JsonBlock label="Input" value={step.inputJson} />
      <JsonBlock label="Output" value={step.outputJson} />
      {!failed && !step.inputJson && !step.outputJson && sqlQueries.length === 0 && (
        <p className="text-sm text-slate-400">No input, output or SQL was captured for this step.</p>
      )}
      {sqlQueries.length > 0 && (
        <>
          <DetailHeading>SQL queries ({sqlQueries.length})</DetailHeading>
          <div className="flex flex-col gap-2">
            {sqlQueries.map((sql, index) => (
              <div key={index} className="overflow-hidden rounded-lg border border-emerald-500/25">
                <div className="flex items-center justify-between border-b border-line bg-ink-950 px-3 py-1">
                  <span className="font-mono text-xs text-slate-400">query {index + 1}</span>
                  <CopyButton text={sql} />
                </div>
                <pre className="scrollbar-thin overflow-x-auto bg-ink-950 px-3 py-2.5 font-mono text-[13px] leading-relaxed whitespace-pre-wrap text-emerald-100">
                  {sql}
                </pre>
              </div>
            ))}
          </div>
        </>
      )}
    </DetailShell>
  )
}
