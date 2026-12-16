import { AlertTriangle, CheckCircle2, X } from 'lucide-react'
import { formatDurationMs, spanKind } from '../../constants/tracing'

function Field({ label, children }) {
  return (
    <div>
      <dt className="text-xs font-semibold tracking-widest text-slate-400 uppercase">
        {label}
      </dt>
      <dd className="mt-0.5 font-mono text-sm break-all text-slate-100">{children}</dd>
    </div>
  )
}

/**
 * Detail panel for the selected span: service, operation, kind, duration,
 * status, IDs, and every attribute as a text table. Attribute values are
 * rendered as text only (never HTML), so span data cannot inject markup.
 */
export default function SpanDetail({ span, onClose }) {
  if (!span) return null
  const kind = spanKind(span.kind)
  const failed = span.status === 'error'
  const attributes =
    span.attributes && typeof span.attributes === 'object'
      ? Object.entries(span.attributes)
      : []
  const errorDetail =
    span.attributes?.error ?? span.attributes?.['error.message'] ?? span.attributes?.message

  return (
    <section
      aria-label="Span details"
      className={`overflow-hidden rounded-xl border ${failed ? 'border-red-500/40' : 'border-line'} bg-ink-850`}
    >
      <div className="flex flex-wrap items-center gap-3 border-b border-line bg-ink-900 px-4 py-3">
        {failed ? (
          <AlertTriangle size={16} className="shrink-0 text-red-300" aria-hidden="true" />
        ) : (
          <CheckCircle2 size={16} className="shrink-0 text-emerald-300" aria-hidden="true" />
        )}
        <h3 className="min-w-0 flex-1 font-mono text-sm font-semibold break-all text-white">
          {span.operationName || '(unnamed operation)'}
        </h3>
        <span
          className={`rounded-md border px-2 py-0.5 text-xs font-semibold ${
            failed
              ? 'border-red-500/40 bg-red-500/10 text-red-200'
              : 'border-emerald-500/40 bg-emerald-500/10 text-emerald-200'
          }`}
        >
          {failed ? 'Failed' : 'OK'}
        </span>
        <button
          type="button"
          onClick={onClose}
          aria-label="Close span details"
          className="shrink-0 rounded-lg p-1.5 text-slate-300 transition-colors hover:bg-white/10 hover:text-white"
        >
          <X size={15} aria-hidden="true" />
        </button>
      </div>

      <div className="px-4 py-4">
        {failed && (
          <p role="alert" className="mb-4 rounded-lg border border-red-500/40 bg-red-500/10 px-3 py-2.5 text-sm leading-relaxed text-red-100">
            This span failed
            {errorDetail ? (
              <>
                : <span className="font-mono break-all">{String(errorDetail)}</span>
              </>
            ) : (
              ' — see its attributes below for the error detail.'
            )}
          </p>
        )}

        <dl className="grid grid-cols-2 gap-4 lg:grid-cols-4">
          <Field label="Service">{span.serviceName ?? 'Unknown'}</Field>
          <Field label="Kind">
            {kind.label}
            {span.kind && !['server', 'client', 'db', 'internal'].includes(span.kind)
              ? ` (${span.kind})`
              : ''}
          </Field>
          <Field label="Duration">{formatDurationMs(span.durationMs)}</Field>
          <Field label="Status">{span.status ?? 'unknown'}</Field>
          <Field label="Span ID">{span.spanId ?? '—'}</Field>
          <Field label="Parent span">{span.parentSpanId ?? '— (root)'}</Field>
          <Field label="Started">
            {typeof span.startEpochMs === 'number'
              ? new Date(span.startEpochMs).toLocaleTimeString([], {
                  hour: '2-digit', minute: '2-digit', second: '2-digit',
                })
              : '—'}
          </Field>
          <Field label="Trace ID">{span.traceId ?? '—'}</Field>
        </dl>

        <h4 className="mt-5 text-xs font-semibold tracking-widest text-slate-300 uppercase">
          Attributes
        </h4>
        {attributes.length === 0 ? (
          <p className="mt-2 text-sm text-slate-400">
            This span carries no attributes.
          </p>
        ) : (
          <div className="mt-2 overflow-x-auto rounded-xl border border-line">
            <table className="w-full text-left text-sm">
              <tbody>
                {attributes.map(([name, value]) => (
                  <tr key={name} className="border-b border-line last:border-b-0">
                    <th
                      scope="row"
                      className="bg-ink-900 px-3 py-2 align-top font-mono text-[13px] font-medium whitespace-nowrap text-slate-300"
                    >
                      {name}
                    </th>
                    <td className="px-3 py-2 font-mono text-[13px] break-all text-slate-100">
                      {typeof value === 'object' && value !== null
                        ? JSON.stringify(value)
                        : String(value)}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </div>
    </section>
  )
}
