import { AlertCircle, AlertTriangle, CheckCircle2, Info, X } from 'lucide-react'

/**
 * Shared feedback components. Every failure in the UI is shown through one
 * of these — icon + plain-English title + what to do next — never colour
 * alone and never only in the console.
 */

const TONES = {
  error: {
    icon: AlertCircle,
    box: 'border-red-500/40 bg-red-500/10',
    iconClass: 'text-red-300',
    titleClass: 'text-red-200',
  },
  warning: {
    icon: AlertTriangle,
    box: 'border-amber-500/40 bg-amber-500/10',
    iconClass: 'text-amber-300',
    titleClass: 'text-amber-200',
  },
  success: {
    icon: CheckCircle2,
    box: 'border-emerald-500/40 bg-emerald-500/10',
    iconClass: 'text-emerald-300',
    titleClass: 'text-emerald-200',
  },
  info: {
    icon: Info,
    box: 'border-violet-500/40 bg-violet-500/10',
    iconClass: 'text-violet-300',
    titleClass: 'text-violet-200',
  },
  neutral: {
    icon: Info,
    box: 'border-line-strong bg-ink-800',
    iconClass: 'text-slate-300',
    titleClass: 'text-slate-100',
  },
}

/**
 * Inline banner: what happened, why it matters, and (via children/actions)
 * what to do about it.
 */
export function Notice({ tone = 'info', icon: Icon, title, children, actions, onDismiss }) {
  const style = TONES[tone] ?? TONES.info
  const NoticeIcon = Icon ?? style.icon
  return (
    <div
      role={tone === 'error' ? 'alert' : 'status'}
      className={`fade-in flex items-start gap-3 rounded-xl border px-4 py-3 ${style.box}`}
    >
      <NoticeIcon size={18} className={`mt-0.5 shrink-0 ${style.iconClass}`} aria-hidden="true" />
      <div className="min-w-0 flex-1">
        {title && <p className={`text-sm font-semibold ${style.titleClass}`}>{title}</p>}
        {children && <div className="mt-1 text-sm leading-relaxed text-slate-200">{children}</div>}
        {actions && <div className="mt-3 flex flex-wrap items-center gap-2">{actions}</div>}
      </div>
      {onDismiss && (
        <button
          type="button"
          onClick={onDismiss}
          aria-label="Dismiss this message"
          className="shrink-0 rounded-lg p-1 text-slate-300 transition-colors hover:bg-white/10 hover:text-white"
        >
          <X size={16} aria-hidden="true" />
        </button>
      )}
    </div>
  )
}

/**
 * Centered full-panel state for loading / empty / error screens, with an
 * optional action (usually Retry).
 */
export function StatePanel({ icon: Icon, title, children, actions, tone = 'neutral' }) {
  const iconBox =
    tone === 'error'
      ? 'border-red-500/40 bg-red-500/10 text-red-300'
      : tone === 'warning'
        ? 'border-amber-500/40 bg-amber-500/10 text-amber-300'
        : 'border-violet-500/30 bg-violet-500/10 text-violet-300'
  return (
    <div className="fade-in mx-auto flex max-w-lg flex-col items-center px-6 py-14 text-center">
      {Icon && (
        <div
          className={`mb-4 flex h-14 w-14 items-center justify-center rounded-2xl border ${iconBox}`}
        >
          <Icon size={26} aria-hidden="true" />
        </div>
      )}
      <h2 className="text-base font-semibold text-white">{title}</h2>
      {children && <div className="mt-2 text-sm leading-relaxed text-slate-300">{children}</div>}
      {actions && <div className="mt-5 flex flex-wrap items-center justify-center gap-2">{actions}</div>}
    </div>
  )
}

const SKELETON_WIDTHS = ['w-[55%]', 'w-[49%]', 'w-[43%]', 'w-[37%]', 'w-[31%]']

/** Pulsing placeholder rows shown while a list loads. */
export function SkeletonRows({ rows = 5, label = 'Loading…' }) {
  return (
    <div role="status" aria-label={label} className="flex flex-col gap-2">
      <span className="sr-only">{label}</span>
      {Array.from({ length: rows }, (_, i) => (
        <div
          key={i}
          aria-hidden="true"
          className="flex items-center gap-3 rounded-xl border border-line bg-ink-850 px-4 py-3.5"
        >
          <span className="h-5 w-14 shrink-0 animate-pulse rounded bg-white/10" />
          <span
            className={`h-4 animate-pulse rounded bg-white/10 ${SKELETON_WIDTHS[i % SKELETON_WIDTHS.length]}`}
          />
          <span className="ml-auto h-4 w-20 shrink-0 animate-pulse rounded bg-white/5" />
        </div>
      ))}
    </div>
  )
}

/** Primary (violet) button used for the main action in a notice/panel. */
export function PrimaryButton({ children, className = '', ...props }) {
  return (
    <button
      type="button"
      className={`inline-flex items-center gap-2 rounded-lg bg-violet-600 px-3.5 py-2 text-sm font-semibold text-white shadow-sm shadow-violet-950/50 transition-colors hover:bg-violet-500 disabled:cursor-not-allowed disabled:opacity-50 ${className}`}
      {...props}
    >
      {children}
    </button>
  )
}

/** Secondary (outline) button used beside a PrimaryButton. */
export function SecondaryButton({ children, className = '', ...props }) {
  return (
    <button
      type="button"
      className={`inline-flex items-center gap-2 rounded-lg border border-line-strong bg-ink-800 px-3.5 py-2 text-sm font-semibold text-slate-200 transition-colors hover:border-violet-500/50 hover:text-white disabled:cursor-not-allowed disabled:opacity-50 ${className}`}
      {...props}
    >
      {children}
    </button>
  )
}
