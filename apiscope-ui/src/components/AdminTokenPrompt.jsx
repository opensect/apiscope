import { useId, useState } from 'react'
import { KeyRound } from 'lucide-react'
import { Notice, PrimaryButton, SecondaryButton } from './Notice'
import { ADMIN_TOKEN_HEADER, CONFIG_PROPERTIES } from '../constants/config'

/**
 * Shared admin-token prompt for every protected action (reindex, Flow
 * execute, API Testing send/mock). One token, kept in memory only and
 * reused for all of them in this session — the copy says so, so entering
 * it once here is never a surprise elsewhere.
 */
export default function AdminTokenPrompt({
  title,
  actionLabel,
  rejected = false,
  onSubmit,
  onDismiss,
}) {
  const [token, setToken] = useState('')
  const inputId = useId()

  const submit = (event) => {
    event.preventDefault()
    if (!token.trim()) return
    onSubmit(token.trim())
    setToken('')
  }

  return (
    <Notice
      tone="warning"
      icon={KeyRound}
      title={rejected ? 'That admin token was rejected' : title}
      onDismiss={onDismiss}
    >
      <p>
        This action is protected: it needs a loopback caller, a logged-in
        user, or the admin token. Enter the value of{' '}
        <code className="rounded bg-ink-950 px-1.5 py-0.5 font-mono text-xs text-amber-200">
          {CONFIG_PROPERTIES.adminToken}
        </code>{' '}
        from your application configuration. It is kept in memory only —
        cleared on page reload, never saved to browser storage — sent as
        the{' '}
        <code className="rounded bg-ink-950 px-1.5 py-0.5 font-mono text-xs text-amber-200">
          {ADMIN_TOKEN_HEADER}
        </code>{' '}
        header, and reused for reindex, Flow Tracer and API Testing in
        this session.
      </p>
      <form onSubmit={submit} className="mt-3 flex flex-wrap items-center gap-2">
        <label htmlFor={inputId} className="sr-only">
          Admin token (value of the admin-token property)
        </label>
        <input
          id={inputId}
          type="password"
          autoComplete="off"
          value={token}
          onChange={(event) => setToken(event.target.value)}
          placeholder="Admin token"
          className="min-w-56 flex-1 rounded-lg border border-line-strong bg-ink-900 px-3 py-2 font-mono text-sm text-slate-100 placeholder:font-sans placeholder:text-slate-400 focus:border-amber-500/60"
        />
        <PrimaryButton type="submit" disabled={!token.trim()}>
          Save token &amp; {actionLabel}
        </PrimaryButton>
        <SecondaryButton onClick={onDismiss}>Cancel</SecondaryButton>
      </form>
    </Notice>
  )
}
