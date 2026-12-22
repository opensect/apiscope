import { useCallback, useRef, useState } from 'react'
import { requestReindex } from '../api/reindexApi'
import { useStatus } from './useStatus'
import { useTokens } from './useTokens'

/**
 * Shared reindex flow used by AI Chat (health banner) and API Explorer —
 * one implementation, one set of plain-English outcomes:
 *
 *   idle | running | done | already-running | needs-token | failed | unreachable
 *
 * Mutating endpoints are protected by default: loopback callers, a valid
 * admin token, or a logged-in user may reindex. A 403 answer prompts for
 * the token inline when one is configured; otherwise it explains the fix. The
 * token is kept in memory only (shared TokenContext, cleared on page
 * reload, never written to browser storage) and sent as the
 * admin-token header (see constants/config.js). Status is refreshed after every
 * attempt so the strip/banner immediately reflect the new index state.
 */
export function useReindex() {
  const { status, refresh: refreshStatus } = useStatus()
  const { adminToken, setAdminToken } = useTokens()
  const [phase, setPhase] = useState('idle')
  const [message, setMessage] = useState(null)
  const [tokenWasRejected, setTokenWasRejected] = useState(false)
  const runningRef = useRef(false)

  const attempt = useCallback(
    async (tokenToUse) => {
      if (runningRef.current) return
      runningRef.current = true
      setPhase('running')
      setMessage(null)
      try {
        const result = await requestReindex(tokenToUse || undefined)
        switch (result.outcome) {
          case 'done':
            setPhase('done')
            setMessage(
              'Reindex started in the AI service. The banner at the top ' +
                'of AI Chat shows the indexing state — answers come from ' +
                'the refreshed index once it is ready.',
            )
            break
          case 'already-running':
            setPhase('already-running')
            setMessage(
              'A reindex is already running on the server. Wait for it to ' +
                'finish — the banner at the top of AI Chat shows the ' +
                'indexing state.',
            )
            break
          case 'forbidden':
            if (status?.adminTokenRequired || status?.protection?.adminTokenConfigured) {
              setTokenWasRejected(Boolean(tokenToUse))
              if (tokenToUse) setAdminToken('')
              setPhase('needs-token')
              setMessage(null)
            } else {
              setPhase('failed')
              setMessage(
                result.serverMessage ??
                  'Reindexing is protected: open this UI from localhost, log in, ' +
                    'or set an admin token and enter it here.',
              )
            }
            break
          case 'timeout':
            setPhase('unreachable')
            setMessage(
              'The reindex did not answer in time, so this page gave up ' +
                'waiting — it may still be running on the server. Check ' +
                'the banner at the top of AI Chat before trying again.',
            )
            break
          case 'unreachable':
            setPhase('unreachable')
            setMessage(
              "Couldn't reach the backend to start the reindex. Check that your " +
                'Spring Boot app is running, then try again.',
            )
            break
          default:
            setPhase('failed')
            setMessage(
              `Reindexing failed on the server (HTTP ${result.status}). ` +
                (result.serverMessage ? `Server said: ${result.serverMessage} ` : '') +
                'Check the application logs — common causes are the embedding model ' +
                'or the AI service being unavailable — fix the cause, then try again.',
            )
        }
      } finally {
        runningRef.current = false
        refreshStatus()
      }
    },
    [refreshStatus, setAdminToken, status?.adminTokenRequired, status?.protection?.adminTokenConfigured],
  )

  /** Starts a reindex, prompting for the admin token first if one is required. */
  const run = useCallback(() => {
    const token = adminToken
    // Loopback callers need no token; only prompt up front when this page
    // was clearly not opened via localhost. A 403 still prompts inline.
    const viaLocalhost = ['localhost', '127.0.0.1', '::1'].includes(
      window.location.hostname,
    )
    if (status?.adminTokenRequired && !token && !viaLocalhost) {
      setTokenWasRejected(false)
      setPhase('needs-token')
      setMessage(null)
      return
    }
    attempt(token)
  }, [attempt, status?.adminTokenRequired, adminToken])

  /** Keeps the entered token in memory and retries with it. */
  const submitToken = useCallback(
    (token) => {
      const trimmed = token.trim()
      if (!trimmed) return
      setAdminToken(trimmed)
      attempt(trimmed)
    },
    [attempt, setAdminToken],
  )

  const dismiss = useCallback(() => {
    if (runningRef.current) return
    setPhase('idle')
    setMessage(null)
    setTokenWasRejected(false)
  }, [])

  return { phase, message, tokenWasRejected, run, submitToken, dismiss }
}
