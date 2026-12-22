import { useCallback, useEffect, useState } from 'react'
import { Loader2, RefreshCw, Trash2 } from 'lucide-react'
import { Notice, SecondaryButton } from '../Notice'
import { providerLabel } from '../../constants/providers'
import { fetchLlmUsage, resetLlmUsage } from '../../api/llmSettingsApi'

/**
 * LLM usage counters (in memory, since app start or last reset):
 * requests/successes/errors per provider + model + capability, and
 * token totals only where the provider reported them — otherwise the
 * table says tokens are unavailable instead of inventing numbers.
 */
export default function UsageSection({ runProtected, unavailableSummary }) {
  const [usage, setUsage] = useState(null)
  const [error, setError] = useState(null)
  const [busy, setBusy] = useState(false)

  const refresh = useCallback(async () => {
    setBusy(true)
    try {
      setUsage(await fetchLlmUsage())
      setError(null)
    } catch (err) {
      setError(
        err?.serverMessage ?? err?.message ?? 'Could not load usage counters.',
      )
    } finally {
      setBusy(false)
    }
  }, [])

  useEffect(() => {
    refresh()
  }, [refresh])

  const reset = async () => {
    setBusy(true)
    setError(null)
    try {
      const result = await runProtected((adminToken) =>
        resetLlmUsage(adminToken),
      )
      if (result != null) setUsage(result)
    } catch (err) {
      setError(
        err?.serverMessage ?? err?.message ?? 'Could not clear usage counters.',
      )
    } finally {
      setBusy(false)
    }
  }

  const entries = usage?.entries ?? []
  const totals = entries.reduce(
    (sum, entry) => ({
      requests: sum.requests + entry.requests,
      errors: sum.errors + entry.errors,
      totalTokens:
        entry.totalTokens == null
          ? sum.totalTokens
          : (sum.totalTokens ?? 0) + entry.totalTokens,
    }),
    { requests: 0, errors: 0, totalTokens: null },
  )
  const since = usage?.since ? new Date(usage.since) : null

  const formatTokens = (entry) => {
    if (entry.tokenReports === 0) return 'unavailable'
    const parts = []
    if (entry.promptTokens != null) {
      parts.push(`in ${entry.promptTokens.toLocaleString()}`)
    }
    if (entry.completionTokens != null) {
      parts.push(`out ${entry.completionTokens.toLocaleString()}`)
    }
    if (entry.totalTokens != null) {
      parts.push(`total ${entry.totalTokens.toLocaleString()}`)
    }
    return parts.length > 0 ? parts.join(' · ') : 'unavailable'
  }

  return (
    <section
      aria-label="LLM usage"
      className="rounded-2xl border border-line bg-ink-850 p-4"
    >
      <div className="flex flex-wrap items-start gap-2">
        <div className="min-w-0 flex-1">
          <h3 className="text-sm font-semibold text-white">Usage</h3>
          <p className="mt-0.5 text-sm text-slate-400">
            Counters kept in memory
            {since && !Number.isNaN(since.getTime())
              ? ` since ${since.toLocaleString()}`
              : ''}
            . Token numbers appear only where the provider reports them.
          </p>
        </div>
        <SecondaryButton onClick={refresh} disabled={busy}>
          {busy ? (
            <Loader2 size={14} className="animate-spin" aria-hidden="true" />
          ) : (
            <RefreshCw size={14} aria-hidden="true" />
          )}
          Refresh
        </SecondaryButton>
        <SecondaryButton onClick={reset} disabled={busy || entries.length === 0}>
          <Trash2 size={14} aria-hidden="true" />
          Reset
        </SecondaryButton>
      </div>

      {error && (
        <div className="mt-3">
          <Notice tone="error" title="Usage unavailable">
            <p>{unavailableSummary ?? error}</p>
          </Notice>
        </div>
      )}

      {!error && entries.length === 0 && (
        <p className="mt-3 text-sm text-slate-400">
          No LLM calls counted yet. Chat, mock-data generation, and indexing
          will show up here.
        </p>
      )}

      {entries.length > 0 && (
        <>
          <div className="scrollbar-thin mt-3 overflow-x-auto">
            <table className="w-full min-w-[560px] text-left text-sm">
              <thead>
                <tr className="border-b border-line text-xs tracking-widest text-slate-400 uppercase">
                  <th scope="col" className="py-2 pr-3 font-semibold">Provider · model</th>
                  <th scope="col" className="py-2 pr-3 font-semibold">Use</th>
                  <th scope="col" className="py-2 pr-3 font-semibold">Requests</th>
                  <th scope="col" className="py-2 pr-3 font-semibold">Errors</th>
                  <th scope="col" className="py-2 pr-3 font-semibold">Tokens</th>
                  <th scope="col" className="py-2 font-semibold">Last used</th>
                </tr>
              </thead>
              <tbody>
                {entries.map((entry) => (
                  <tr
                    key={`${entry.provider}|${entry.model}|${entry.capability}`}
                    className="border-b border-line/60 last:border-0"
                  >
                    <td className="py-2 pr-3">
                      <span className="font-medium text-slate-100">
                        {providerLabel(entry.provider) ?? entry.provider}
                      </span>{' '}
                      <code className="font-mono text-xs text-violet-200">
                        {entry.model}
                      </code>
                    </td>
                    <td className="py-2 pr-3 text-slate-300">
                      {entry.capability === 'embedding' ? 'Embeddings' : 'Chat'}
                    </td>
                    <td className="py-2 pr-3 font-mono text-slate-200">
                      {entry.requests.toLocaleString()}
                    </td>
                    <td className="py-2 pr-3 font-mono text-slate-200">
                      {entry.errors.toLocaleString()}
                    </td>
                    <td className="py-2 pr-3 text-slate-300">
                      {formatTokens(entry)}
                      {entry.tokenReports > 0 &&
                        entry.tokenReports < entry.successes && (
                          <span className="text-slate-400">
                            {' '}
                            ({entry.tokenReports} of {entry.successes} calls
                            reported)
                          </span>
                        )}
                    </td>
                    <td className="py-2 text-slate-400">
                      {entry.lastUsedAt
                        ? new Date(entry.lastUsedAt).toLocaleTimeString()
                        : '—'}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <p className="mt-2 text-xs text-slate-400">
            Totals: {totals.requests.toLocaleString()} requests,{' '}
            {totals.errors.toLocaleString()} errors
            {totals.totalTokens != null &&
              `, ${totals.totalTokens.toLocaleString()} tokens reported`}
            .
          </p>
        </>
      )}
    </section>
  )
}
