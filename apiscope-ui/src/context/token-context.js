import { createContext } from 'react'

/**
 * Context object for in-memory tokens. Kept in its own module so the
 * provider component and the useTokens hook can live in separate files.
 * Value shape is documented in TokenContext.jsx.
 */
export const TokenContext = createContext(null)
