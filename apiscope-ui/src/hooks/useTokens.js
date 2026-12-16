import { useContext } from 'react'
import { TokenContext } from '../context/token-context'

/**
 * Reads the shared in-memory tokens (see TokenContext.jsx). Must be used
 * inside <TokenProvider>. Tokens are never persisted to browser storage.
 */
export function useTokens() {
  const context = useContext(TokenContext)
  if (!context) throw new Error('useTokens must be used inside <TokenProvider>')
  return context
}
