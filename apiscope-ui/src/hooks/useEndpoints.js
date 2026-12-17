import { useContext } from 'react'
import { EndpointsContext } from '../context/endpoints-context'

/**
 * Reads the shared scanned-endpoint list (see EndpointsContext.jsx).
 * Must be used inside <EndpointsProvider>. Every view sees the same
 * list; reload() refreshes it for all of them at once.
 */
export function useEndpoints() {
  const context = useContext(EndpointsContext)
  if (!context) throw new Error('useEndpoints must be used inside <EndpointsProvider>')
  return context
}
