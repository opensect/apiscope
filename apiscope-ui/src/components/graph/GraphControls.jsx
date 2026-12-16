import { Search, X } from 'lucide-react'
import { formatWindow } from './graphUtils'

/** Small shared controls for the graph tabs: window picker, search, toggles. */

/** Time-window selector (5 min / 15 min / 1 hour / 6 hours). */
export function WindowSelector({ options, value, onChange, label = 'Time window' }) {
  return (
    <div className="flex items-center gap-2">
      <span className="text-xs font-semibold tracking-widest text-slate-400 uppercase">
        {label}
      </span>
      <div className="flex overflow-hidden rounded-lg border border-line-strong" role="group" aria-label={label}>
        {options.map((minutes) => {
          const active = minutes === value
          return (
            <button
              key={minutes}
              type="button"
              onClick={() => onChange(minutes)}
              aria-pressed={active}
              className={`px-2.5 py-1.5 text-sm font-semibold transition-colors ${
                active ? 'bg-violet-600 text-white' : 'bg-ink-800 text-slate-300 hover:bg-white/5 hover:text-white'
              }`}
            >
              {formatWindow(minutes)}
            </button>
          )
        })}
      </div>
    </div>
  )
}

/** Search box with a clear button; matches highlight in the graph. */
export function GraphSearch({ value, onChange, placeholder, label }) {
  return (
    <div className="relative min-w-44 flex-1 sm:max-w-64">
      <label htmlFor={label} className="sr-only">
        {placeholder}
      </label>
      <Search
        size={15}
        className="pointer-events-none absolute top-1/2 left-2.5 -translate-y-1/2 text-slate-400"
        aria-hidden="true"
      />
      <input
        id={label}
        type="search"
        value={value}
        onChange={(event) => onChange(event.target.value)}
        placeholder={placeholder}
        className="w-full rounded-lg border border-line-strong bg-ink-800 py-1.5 pr-8 pl-8 text-sm text-slate-100 placeholder:text-slate-400 focus:border-violet-500/60"
      />
      {value && (
        <button
          type="button"
          onClick={() => onChange('')}
          aria-label="Clear search"
          className="absolute top-1/2 right-1.5 -translate-y-1/2 rounded p-1 text-slate-400 transition-colors hover:bg-white/10 hover:text-white"
        >
          <X size={14} aria-hidden="true" />
        </button>
      )}
    </div>
  )
}

/** Segmented toggle, e.g. heat mode: Off / Errors / Latency. */
export function SegmentedControl({ options, value, onChange, label }) {
  return (
    <div className="flex items-center gap-2">
      <span className="text-xs font-semibold tracking-widest text-slate-400 uppercase">{label}</span>
      <div className="flex overflow-hidden rounded-lg border border-line-strong" role="group" aria-label={label}>
        {options.map((option) => {
          const active = option.value === value
          return (
            <button
              key={option.value}
              type="button"
              onClick={() => onChange(option.value)}
              aria-pressed={active}
              className={`px-2.5 py-1.5 text-sm font-semibold transition-colors ${
                active ? 'bg-violet-600 text-white' : 'bg-ink-800 text-slate-300 hover:bg-white/5 hover:text-white'
              }`}
            >
              {option.label}
            </button>
          )
        })}
      </div>
    </div>
  )
}
