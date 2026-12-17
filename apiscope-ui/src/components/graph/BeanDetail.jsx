import { ArrowRight } from 'lucide-react'
import { DetailHeading, DetailShell, EndpointLinks } from './DetailPanel'
import { layerColor } from './graphUtils'

function BeanList({ beans, onSelectBean, emptyText }) {
  if (beans.length === 0) return <p className="text-sm text-slate-400">{emptyText}</p>
  return (
    <ul className="flex flex-col gap-1.5">
      {beans.map((bean) => (
        <li key={bean.id}>
          <button
            type="button"
            onClick={() => onSelectBean(bean)}
            className="flex w-full items-center gap-2 rounded-lg border border-line bg-ink-900 px-2.5 py-2 text-left transition-colors hover:border-violet-500/40"
          >
            <svg viewBox="0 0 10 10" className="h-2.5 w-2.5 shrink-0" aria-hidden="true">
              <circle cx="5" cy="5" r="4.5" fill={layerColor(bean.layer)} stroke="rgba(255,255,255,0.3)" />
            </svg>
            <span className="min-w-0 flex-1">
              <span className="block truncate text-sm font-semibold text-slate-100">
                {bean.label ?? bean.id}
              </span>
              <span className="block truncate text-xs text-slate-400">
                {bean.layer ?? 'other'}
                {bean.packageName ? ` · ${bean.packageName}` : ''}
              </span>
            </span>
            <ArrowRight size={14} className="shrink-0 text-slate-500" aria-hidden="true" />
          </button>
        </li>
      ))}
    </ul>
  )
}

/**
 * Detail for one Spring bean: class, package, layer, what it depends on,
 * what depends on it (both clickable, jumping the graph), and the
 * endpoints it serves.
 */
export default function BeanDetail({ bean, dependencies, dependents, onSelectBean, onOpenEndpoint, onClose }) {
  return (
    <DetailShell title={bean.label ?? bean.id} subtitle={bean.className} onClose={onClose}>
      <dl className="space-y-1.5 text-sm text-slate-300">
        <div className="flex gap-2">
          <dt className="w-24 shrink-0 text-slate-400">Layer</dt>
          <dd className="flex items-center gap-2 font-medium text-slate-100 capitalize">
            <svg viewBox="0 0 10 10" className="h-2.5 w-2.5" aria-hidden="true">
              <circle cx="5" cy="5" r="4.5" fill={layerColor(bean.layer)} stroke="rgba(255,255,255,0.3)" />
            </svg>
            {bean.layer ?? 'other'}
          </dd>
        </div>
        {bean.packageName && (
          <div className="flex gap-2">
            <dt className="w-24 shrink-0 text-slate-400">Package</dt>
            <dd className="font-mono break-all text-slate-100">{bean.packageName}</dd>
          </div>
        )}
        {bean.className && (
          <div className="flex gap-2">
            <dt className="w-24 shrink-0 text-slate-400">Class</dt>
            <dd className="font-mono break-all text-slate-100">{bean.className}</dd>
          </div>
        )}
      </dl>

      <DetailHeading>Depends on ({dependencies.length})</DetailHeading>
      <BeanList
        beans={dependencies}
        onSelectBean={onSelectBean}
        emptyText="This bean does not depend on any other shown bean."
      />

      <DetailHeading>Used by ({dependents.length})</DetailHeading>
      <BeanList
        beans={dependents}
        onSelectBean={onSelectBean}
        emptyText="No shown bean depends on this one."
      />

      <DetailHeading>Endpoints</DetailHeading>
      <EndpointLinks
        endpoints={bean.endpoints}
        onOpenEndpoint={onOpenEndpoint}
        emptyText="This bean does not serve any REST endpoint directly."
      />
    </DetailShell>
  )
}
