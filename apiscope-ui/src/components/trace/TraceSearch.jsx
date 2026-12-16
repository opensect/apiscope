import { useEffect, useId, useState } from 'react'
import { Loader2, Search } from 'lucide-react'
import { PrimaryButton } from '../Notice'

/**
 * Trace-ID search box: paste an ID, press Load trace (or Enter).
 * `initialTraceId`/`nonce` pre-fill and auto-load when arriving from a
 * completed live trace.
 */
export default function TraceSearch({ onLoad, loading, initialTraceId, nonce }) {
  const [value, setValue] = useState('')
  const inputId = useId()

  useEffect(() => {
    if (initialTraceId) {
      setValue(initialTraceId)
      onLoad(initialTraceId)
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [nonce])

  const submit = (event) => {
    event.preventDefault()
    if (value.trim()) onLoad(value)
  }

  return (
    <form onSubmit={submit} className="flex flex-wrap items-end gap-3">
      <div className="min-w-56 flex-1">
        <label
          htmlFor={inputId}
          className="text-xs font-semibold tracking-widest text-slate-300 uppercase"
        >
          Trace ID
        </label>
        <input
          id={inputId}
          value={value}
          onChange={(event) => setValue(event.target.value)}
          placeholder="Paste a trace ID, e.g. from a log line or response header"
          autoComplete="off"
          spellCheck={false}
          className="mt-1.5 w-full rounded-lg border border-line-strong bg-ink-800 px-3 py-2 font-mono text-sm text-slate-100 placeholder:font-sans placeholder:text-slate-400 focus:border-violet-500/60"
        />
      </div>
      <PrimaryButton type="submit" disabled={loading || !value.trim()}>
        {loading ? (
          <>
            <Loader2 size={15} className="animate-spin" aria-hidden="true" />
            Loading…
          </>
        ) : (
          <>
            <Search size={15} aria-hidden="true" />
            Load trace
          </>
        )}
      </PrimaryButton>
    </form>
  )
}
