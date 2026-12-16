const TONE_CLASSES = {
  ok: 'border-emerald-500/40 bg-emerald-500/10 text-emerald-200',
  warn: 'border-amber-500/40 bg-amber-500/10 text-amber-200',
  bad: 'border-red-500/40 bg-red-500/10 text-red-200',
  neutral: 'border-line bg-ink-800 text-slate-200',
}

/** One status-strip pill: icon + label + value, never colour alone. */
export default function StatusItem({
  icon: Icon, label, value, tone = 'neutral', title, spin = false,
}) {
  return (
    <span
      title={title}
      className={`inline-flex max-w-full items-center gap-2 rounded-full border px-3 py-1.5 text-xs sm:text-sm ${TONE_CLASSES[tone]}`}
    >
      <Icon size={15} className={`shrink-0 ${spin ? 'animate-spin' : ''}`} aria-hidden="true" />
      <span className="shrink-0 font-medium text-slate-300">{label}:</span>
      <span className="truncate font-semibold">{value}</span>
    </span>
  )
}
