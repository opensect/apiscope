/**
 * Consistent view header: icon, title (the page's h1), a one-line plain
 * description of what the view does, and optional actions on the right.
 */
export default function PageHeader({ icon: Icon, title, description, actions }) {
  return (
    <div className="shrink-0 border-b border-line bg-ink-850/70 px-4 py-4 sm:px-6">
      <div className="flex flex-wrap items-center gap-3">
        <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-xl border border-violet-500/30 bg-violet-600/15">
          <Icon size={19} className="text-violet-300" aria-hidden="true" />
        </div>
        <div className="min-w-0 flex-1">
          <h1 className="text-base font-semibold text-white">{title}</h1>
          {description && <p className="mt-0.5 text-sm text-slate-300">{description}</p>}
        </div>
        {actions && <div className="flex flex-wrap items-center gap-2">{actions}</div>}
      </div>
    </div>
  )
}
