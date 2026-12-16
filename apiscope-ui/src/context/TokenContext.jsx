import { useMemo, useState } from 'react'
import { TokenContext } from './token-context'

/**
 * The one shared home for tokens: the bearer token for secured endpoints
 * (API Explorer Try It, Flow Tracer, API Testing) and the admin token for
 * reindexing.
 *
 * MEMORY ONLY, by design: tokens live in React state and are never written
 * to localStorage/sessionStorage/cookies, so they are gone on page reload
 * and cannot be read back by other scripts or later sessions. The UI copy
 * tells the user this wherever a token is entered.
 *
 * Value: { bearerToken, setBearerToken, adminToken, setAdminToken }
 */
export function TokenProvider({ children }) {
  const [bearerToken, setBearerToken] = useState('')
  const [adminToken, setAdminToken] = useState('')

  const value = useMemo(
    () => ({ bearerToken, setBearerToken, adminToken, setAdminToken }),
    [bearerToken, adminToken],
  )

  return <TokenContext.Provider value={value}>{children}</TokenContext.Provider>
}
