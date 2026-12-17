import { AlertCircle, AlertTriangle, CheckCircle2, Loader2, Square, Zap } from 'lucide-react'
import { Notice, PrimaryButton, SecondaryButton } from './Notice'
import { LIMITS } from '../constants/config'

/** Progress-bar width in 5% steps (class-based, CSP-safe: no inline styles). */
const PROGRESS_WIDTHS = [
  'w-0', 'w-[5%]', 'w-[10%]', 'w-[15%]', 'w-[20%]', 'w-[25%]', 'w-[30%]',
  'w-[35%]', 'w-[40%]', 'w-[45%]', 'w-1/2', 'w-[55%]', 'w-[60%]', 'w-[65%]',
  'w-[70%]', 'w-[75%]', 'w-[80%]', 'w-[85%]', 'w-[90%]', 'w-[95%]', 'w-full',
]
const progressWidthClass = (done, total) =>
  PROGRESS_WIDTHS[total ? Math.round((done / total) * 20) : 0]

/**
 * Metrics warm-up feedback: confirmation (it calls endpoints for real,
 * DELETE excluded), progress with cancel, and the honest outcome —
 * only 2xx counts as ok; other answers are listed by status.
 * State lives in ApiExplorer; this component only renders it.
 */
export default function WarmupNotice({
  warmup,
  endpointCount,
  skippedDeleteCount = 0,
  onConfirm,
  onCancel,
  onDismiss,
}) {
  const respondedText = Object.entries(warmup.respondedStatuses ?? {})
    .sort(([a], [b]) => Number(a) - Number(b))
    .map(([status, count]) => `${count} answered ${status}`)
    .join(', ')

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
                Call {endpointCount} endpoints
              </PrimaryButton>
              <SecondaryButton onClick={onDismiss}>Cancel</SecondaryButton>
            </>
          }
        >
          <p>
            This sends one <strong>real request</strong> to each of the{' '}
            {endpointCount} non-DELETE endpoints (empty JSON body for
            POST/PUT/PATCH, placeholder path values, your bearer token if
            set), at most {LIMITS.warmupConcurrency} at a time, so
            Micrometer records metrics for each.{' '}
            {skippedDeleteCount > 0 &&
              `${skippedDeleteCount} DELETE endpoint${skippedDeleteCount === 1 ? ' is' : 's are'} ` +
                'never called, so warm-up cannot delete data. '}
            On a real app the other calls can still create or change data
            — only do this where that is safe.
          </p>
        </Notice>
      )}

      {warmup.phase === 'running' && (
        <Notice
          tone="info"
          icon={Loader2}
          title="Warming up metrics…"
          actions={
            <SecondaryButton onClick={onCancel}>
              <Square size={14} aria-hidden="true" /> Cancel warm-up
            </SecondaryButton>
          }
        >
          <p>
            Called {warmup.done} of {warmup.total} endpoints so far
            {warmup.skippedDelete > 0 &&
              ` (${warmup.skippedDelete} DELETE skipped)`}
            . Cancelling stops further calls; requests already sent
            cannot be undone.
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
          tone={
            warmup.cancelled || warmup.failed > 0 || warmup.responded > 0
              ? 'warning'
              : warmup.ok === 0
                ? 'error'
                : 'success'
          }
          icon={warmup.ok === 0 && !warmup.cancelled ? AlertCircle : CheckCircle2}
          title={
            warmup.cancelled
              ? 'Warm-up cancelled'
              : warmup.ok === 0
                ? 'Warm-up finished, but no endpoint answered successfully'
                : 'Warm-up finished'
          }
          onDismiss={onDismiss}
        >
          <p>
            {warmup.ok} of {warmup.total} endpoints answered successfully
            (2xx)
            {warmup.responded > 0 &&
              `; ${warmup.responded} responded with an error status (${respondedText}) — ` +
                'reached, but not successful, often because of the placeholder values'}
            {warmup.failed > 0 &&
              `; ${warmup.failed} could not be reached (network error or timeout)`}
            {warmup.skippedDelete > 0 &&
              `; ${warmup.skippedDelete} DELETE endpoint${warmup.skippedDelete === 1 ? ' was' : 's were'} skipped`}
            .{' '}
            {warmup.cancelled
              ? 'Calls that had not started were not sent.'
              : warmup.ok === 0 && warmup.responded === 0
                ? 'Your app may have stopped — check that it is running, then try again.'
                : `Metrics badges refresh about every ${LIMITS.metricsPollMs / 1000} seconds; endpoints that ` +
                  'still say “Metrics not available” may need ' +
                  'spring-boot-starter-actuator on the classpath.'}
          </p>
        </Notice>
      )}
    </>
  )
}
