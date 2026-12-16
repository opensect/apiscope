import { useContext } from 'react'
import { StatusContext } from '../context/status-context'

/**
 * Reads the shared backend-health state (see StatusContext.jsx for the
 * value shape). Must be used inside <StatusProvider>.
 */
export function useStatus() {
  const context = useContext(StatusContext)
  if (!context) throw new Error('useStatus must be used inside <StatusProvider>')
  return context
}
