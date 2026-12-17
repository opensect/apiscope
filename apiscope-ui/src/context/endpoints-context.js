import { createContext } from 'react'

/**
 * Context object for the shared scanned-endpoint list. Kept in its own
 * module so the provider and the useEndpoints hook can live apart.
 * Value shape is documented in EndpointsContext.jsx.
 */
export const EndpointsContext = createContext(null)
