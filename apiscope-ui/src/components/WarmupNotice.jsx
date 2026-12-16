import { AlertCircle, AlertTriangle, CheckCircle2, Loader2, Zap } from 'lucide-react'
import { Notice, PrimaryButton, SecondaryButton } from './Notice'

/** Progress-bar width in 5% steps (class-based, CSP-safe: no inline styles). */
const PROGRESS_WIDTHS = [
  'w-0', 'w-[5%]', 'w-[10%]', 'w-[15%]', 'w-[20%]', 'w-[25%]', 'w-[30%]',
  'w-[35%]', 'w-[40%]', 'w-[45%]', 'w-1/2', 'w-[55%]', 'w-[60%]', 'w-[65%]',
  'w-[70%]', 'w-[75%]', 'w-[80%]', 'w-[85%]', 'w-[90%]', 'w-[95%]', 'w-full',
]
const progressWidthClass = (done, total) =>
  PROGRESS_WIDTHS[total ? Math.round((done / total) * 20) : 0]

/**
 * Metrics warm-up feedback: confirmation (it calls every endpoint for
 * real), progress, and the plain-English outcome. State lives in
 * ApiExplorer; this component only renders it.
 */
export default function WarmupNotice({ warmup, endpointCount, onConfirm, onDismiss }) {
  return (
    <>
      {warmup.phase === 'confirm' && (
        <Notice
          tone="warning"
          icon={AlertTriangle}
          title="Warm up metrics by calling every endpoint?"
          onDismiss={onDismiss}
          actions={
      <>
              <PrimaryButton onClick={onConfirm}>
                <Zap size={14} aria-hidden="true" />
                Call all {endpointCount} endpoints
              </PrimaryButton>
              <SecondaryButton onClick={onDismiss}>
                Cancel
              </SecondaryButton>
      </>
    }
  >
    <p>
      This sends one <strong>real request</strong> to every discovered endpoint
      (empty JSON body for POST/PUT/PATCH, placeholder path values) so
      Micrometer records metrics for each. On a real app that can create or
      change data — only do this where that is safe.
    </p>
  </Notice>
)}

{warmup.phase === 'running' && (
  <Notice tone="info" icon={Loader2} title="Warming up metrics…">
    <p>
      Called {warmup.done} of {warmup.total} endpoints so far.
    </p>
    <div
      className="mt-2 h-2 overflow-hidden rounded-full bg-ink-950"
      role="progressbar"
      aria-valuemin={0}
      aria-valuemax={warmup.total}
      aria-valuenow={warmup.done}
      aria-label="Warm-up progress"
    >
      <div
        className={`h-full rounded-full bg-violet-500 transition-all ${progressWidthClass(warmup.done, warmup.total)}`}
      />
    </div>
  </Notice>
)}

{warmup.phase === 'done' && (
  <Notice
    tone={warmup.ok === 0 ? 'error' : warmup.failed > 0 ? 'warning' : 'success'}
    icon={warmup.ok === 0 ? AlertCircle : CheckCircle2}
    title={
      warmup.ok === 0
        ? 'Warm-up finished, but no endpoint responded'
        : 'Warm-up finished'
    }
    onDismiss={onDismiss}
  >
    <p>
      {warmup.ok} of {warmup.total} endpoints responded
      {warmup.failed > 0 &&
        `; ${warmup.failed} could not be reached (network error or timeout)`}
      .{' '}
      {warmup.ok === 0
        ? 'Your app may have stopped — check that it is running, then try again.'
        : 'Metrics badges refresh about every 30 seconds; endpoints that ' +
          'still say “Metrics not available” may need ' +
          'spring-boot-starter-actuator on the classpath.'}
    </p>
  </Notice>
)}
    </>
  )
}
