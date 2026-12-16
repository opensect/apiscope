import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import './index.css'
import App from './App.jsx'
import ErrorBoundary from './components/ErrorBoundary.jsx'
import { StatusProvider } from './context/StatusContext.jsx'
import { TokenProvider } from './context/TokenContext.jsx'

createRoot(document.getElementById('root')).render(
  <StrictMode>
    <ErrorBoundary>
      <StatusProvider>
        <TokenProvider>
          <App />
        </TokenProvider>
      </StatusProvider>
    </ErrorBoundary>
  </StrictMode>,
)
