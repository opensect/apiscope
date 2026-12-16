import { createContext } from 'react'

/**
 * Context object for backend health. Kept in its own module so the
 * provider component and the useStatus hook can live in separate files.
 * Value shape is documented in StatusContext.jsx.
 */
export const StatusContext = createContext(null)
