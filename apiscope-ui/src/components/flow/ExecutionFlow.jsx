import { useId } from 'react'
import { Loader2, Search, SearchX, X } from 'lucide-react'
import FlowStepCard from '../FlowStepCard'
import { SecondaryButton, StatePanel } from '../Notice'

/**
 * The streamed execution steps, with step search. State (steps, search
 * text) lives in FlowTracer; this only renders it.
 */
export default function ExecutionFlow({
  steps, stepsDropped, visibleSteps, isRunning, stepSearch, setStepSearch,
}) {
  const stepSearchId = useId()

  return (
    <section aria-label="Execution flow">
      <div className="mb-3 flex flex-wrap items-center gap-3">
        <span
          className="h-5 w-1 shrink-0 rounded-full bg-gradient-to-b from-violet-400 to-purple-700"
          aria-hidden="true"
        />
        <h2 className="text-sm font-semibold tracking-wide text-white uppercase">
          Execution flow
        </h2>
        <span className="font-mono text-xs text-slate-400">
          {steps.length} step{steps.length === 1 ? '' : 's'}
          {isRunning ? ' so far' : ''}
        </span>
        {isRunning && (
          <Loader2 size={15} className="animate-spin text-violet-300" aria-hidden="true" />
        )}
      </div>

      {stepsDropped > 0 && (
        <p className="mb-3 text-sm text-amber-200" role="status">
          Showing the most recent {steps.length} steps; {stepsDropped}{' '}
          earlier step{stepsDropped === 1 ? ' was' : 's were'} not kept,
          to limit how much this page holds in memory.
        </p>
      )}

      {steps.length > 1 && (
        <div className="mb-4 flex items-center gap-2 rounded-xl border border-line-strong bg-ink-850 px-3 py-2 focus-within:border-violet-500/60">
          <Search size={15} className="shrink-0 text-slate-400" aria-hidden="true" />
          <label htmlFor={stepSearchId} className="sr-only">
            Search trace steps by class, method or layer
          </label>
          <input
            id={stepSearchId}
            value={stepSearch}
            onChange={(event) => setStepSearch(event.target.value)}
            placeholder="Search steps by class, method, or layer…"
            className="min-w-0 flex-1 bg-transparent text-sm text-slate-100 placeholder:text-slate-400"
          />
          {stepSearch && (
            <>
              <span className="shrink-0 text-xs text-slate-400">
                {visibleSteps.length}/{steps.length}
              </span>
              <button
                type="button"
                onClick={() => setStepSearch('')}
                aria-label="Clear step search"
                className="shrink-0 rounded-md p-0.5 text-slate-300 transition-colors hover:bg-white/10 hover:text-white"
              >
                <X size={15} aria-hidden="true" />
              </button>
            </>
          )}
        </div>
      )}

      <div className="flex flex-col items-stretch">
        {visibleSteps.map((step, index) => (
          <FlowStepCard
            key={`${step.traceId ?? 'step'}-${step.stepIndex}`}
            step={step}
            defaultExpanded={index === 0}
            isLast={index === visibleSteps.length - 1 && !isRunning}
          />
        ))}

        {isRunning && steps.length === 0 && (
          <p className="flex items-center gap-2 py-4 text-sm text-slate-300" role="status">
            <Loader2 size={15} className="animate-spin text-violet-300" aria-hidden="true" />
            Waiting for the first method call…
          </p>
        )}

        {stepSearch && visibleSteps.length === 0 && steps.length > 0 && (
          <StatePanel
            icon={SearchX}
            title={`No steps match “${stepSearch}”`}
            actions={
              <SecondaryButton onClick={() => setStepSearch('')}>
                <X size={14} aria-hidden="true" /> Clear step search
              </SecondaryButton>
            }
          >
            <p>Try a class name, method name, or a layer such as SERVICE.</p>
          </StatePanel>
        )}

        {isRunning && steps.length > 0 && (
          <div className="flex flex-col items-center py-2" aria-hidden="true">
            <span className="h-5 w-px border-l-2 border-dashed border-violet-500/40" />
            <span className="h-2 w-2 animate-pulse rounded-full bg-violet-400" />
          </div>
        )}
      </div>
    </section>
  )
}
