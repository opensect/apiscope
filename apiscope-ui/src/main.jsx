import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import './index.css'
import App from './App.jsx'
import ErrorBoundary from './components/ErrorBoundary.jsx'
import { StatusProvider } from './context/StatusContext.jsx'
import { TokenProvider } from './context/TokenContext.jsx'
import { EndpointsProvider } from './context/EndpointsContext.jsx'

// Providers sit OUTSIDE the root error boundary, and each view has its
// own boundary inside App — one broken view must not lose the tokens,
// chat, or the other views.
createRoot(document.getElementById('root')).render(
  <StrictMode>
    <StatusProvider>
      <TokenProvider>
        <EndpointsProvider>
          <ErrorBoundary>
            <App />
          </ErrorBoundary>
        </EndpointsProvider>
      </TokenProvider>
    </StatusProvider>
  </StrictMode>,
)
