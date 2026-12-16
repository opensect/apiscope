/**
 * Service filter chips for the Explorer, shown only when aggregation
 * brings in more than one service. `services` includes the 'ALL' entry;
 * counts come from the caller so this stays a pure view.
 */
export default function ServiceFilter({ services, counts, total, active, onSelect }) {
  if (services.length <= 2) return null
  return (
    <div className="flex flex-wrap gap-1.5" role="group" aria-label="Filter by service">
      {services.map((service) => {
        const isActive = active === service
        const count = service === 'ALL' ? total : counts[service]
        return (
          <button
            key={service}
            type="button"
            onClick={() => onSelect(service)}
            aria-pressed={isActive}
            className={`rounded-lg px-3 py-2 text-xs font-bold tracking-wide transition-colors ${
              isActive
                ? 'bg-sky-600 text-white'
                : 'border border-line bg-ink-800 text-slate-300 hover:border-line-strong hover:text-white'
            }`}
          >
            {service} <span className="font-semibold opacity-80">({count})</span>
          </button>
        )
      })}
    </div>
  )
}
