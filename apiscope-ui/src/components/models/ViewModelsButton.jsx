import { useCallback, useState } from 'react'
import { ListOrdered } from 'lucide-react'
import ModelCatalogPanel from './ModelCatalogPanel'

/**
 * AI Chat header action that opens the available-models panel. Shown only
 * when the status payload names a real provider (chat or embedding) —
 * with host-configured models APIScope has no key to list models with,
 * so the button stays hidden rather than failing. Providers are derived
 * from the status data, never hardcoded here.
 */
export default function ViewModelsButton({ status }) {
  const [open, setOpen] = useState(false)
  // Stable identity: a new onClose every status poll used to re-run the
  // dialog's focus effect and steal focus while typing.
  const close = useCallback(() => setOpen(false), [])
  const providers = [
    ...new Set(
      [status?.llm?.provider, status?.embedding?.provider].filter(
        (provider) => provider && provider !== 'host',
      ),
    ),
  ]
  if (providers.length === 0) return null

  return (
    <>
      <button
        type="button"
        onClick={() => setOpen(true)}
        title="List the models available to the configured provider, with exact ids to copy into configuration"
        className="inline-flex items-center gap-1.5 rounded-full border border-line-strong bg-ink-800 px-3 py-1.5 text-xs font-semibold text-slate-200 transition-colors hover:border-violet-500/50 hover:text-white sm:text-sm"
      >
        <ListOrdered size={14} aria-hidden="true" />
        View available models
      </button>
      {open && (
        <ModelCatalogPanel providers={providers} onClose={close} />
      )}
    </>
  )
}
