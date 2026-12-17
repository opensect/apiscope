import { Suspense, lazy, useCallback, useMemo, useRef, useState } from 'react'
import { MobileTabBar, MobileTopBar, Sidebar } from './components/AppShell'
import AiChat from './components/AiChat'
import ApiExplorer from './components/ApiExplorer'
import FlowTracer from './components/FlowTracer'
import ApiTester from './components/ApiTester'
import ErrorBoundary from './components/ErrorBoundary'
import LlmSettingsDialog from './components/settings/LlmSettingsDialog'

/**
 * App shell. Every view stays mounted (hidden) once visited — Explorer,
 * Flow Tracer and Distributed Trace included — so warm-up results,
 * traces, forms and the conversation survive tab switches. Hidden
 * views receive active=false and pause their polling/tickers/simulation.
 * Each view sits in its own error boundary inside the providers.
 *
 * The Graph view (and d3-force) loads on first visit only, so the
 * initial bundle every other view pays for stays lean; a failed chunk
 * load can be retried (fresh lazy import per attempt).
 */
export default function App() {
  const [tab, setTab] = useState('explorer')
  // { text, nonce } — the nonce makes asking about the same endpoint twice
  // in a row work, and lets AiChat ignore a question it already consumed.
  const [pendingQuestion, setPendingQuestion] = useState(null)
  const [chatResetKey, setChatResetKey] = useState(0)
  // Cross-view navigation from chat source chips: { method, path, nonce }
  const [explorerFocus, setExplorerFocus] = useState(null)
  const [testingPrefill, setTestingPrefill] = useState(null)
  const [graphVisited, setGraphVisited] = useState(false)
  const [settingsOpen, setSettingsOpen] = useState(false)
  const [graphAttempt, setGraphAttempt] = useState(0)
  const GraphView = useMemo(
    () => lazy(() => import('./components/graph/GraphView')),
    // graphAttempt intentionally recreates the lazy component so a
    // failed chunk load is retried instead of replaying the rejection.
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [graphAttempt],
  )

  const handleTab = useCallback((id) => {
    if (id === 'graph') setGraphVisited(true)
    setTab(id)
  }, [])
  const nonceRef = useRef(0)

  const handleAskAI = useCallback((question) => {
    nonceRef.current += 1
    setPendingQuestion({ text: question, nonce: nonceRef.current })
    setTab('chat')
  }, [])

  const handleSourceSelect = useCallback((source) => {
    nonceRef.current += 1
    setExplorerFocus({ ...source, nonce: nonceRef.current })
    setTab('explorer')
  }, [])

  const handleSourceTest = useCallback((source) => {
    nonceRef.current += 1
    setTestingPrefill({ ...source, nonce: nonceRef.current })
    setTab('testing')
  }, [])

  const handleNewChat = useCallback(() => {
    setChatResetKey((key) => key + 1)
    setPendingQuestion(null)
    setTab('chat')
  }, [])

  const viewClass = (id) =>
    tab === id ? 'flex min-h-0 flex-1 flex-col' : 'hidden'

  return (
    <div className="flex h-dvh overflow-hidden bg-ink-900 text-slate-100">
      <a
        href="#apiscope-main"
        className="sr-only focus:not-sr-only focus:absolute focus:top-2 focus:left-2 focus:z-50 focus:rounded-lg focus:bg-violet-600 focus:px-3 focus:py-2 focus:text-sm focus:font-semibold focus:text-white"
      >
        Skip to content
      </a>
      <Sidebar
        tab={tab}
        onTab={handleTab}
        onNewChat={handleNewChat}
        onOpenSettings={() => setSettingsOpen(true)}
      />

      <div className="flex min-w-0 flex-1 flex-col overflow-hidden">
        <MobileTopBar
          onNewChat={handleNewChat}
          onOpenSettings={() => setSettingsOpen(true)}
        />
        <main id="apiscope-main" className="flex min-h-0 flex-1 flex-col overflow-hidden">
          <div className={viewClass('explorer')}>
            <ErrorBoundary compact label="API Explorer">
              <ApiExplorer
                active={tab === 'explorer'}
                onAskAI={handleAskAI}
                focusEndpoint={explorerFocus}
                onFocusConsumed={() => setExplorerFocus(null)}
              />
            </ErrorBoundary>
          </div>
          <div className={viewClass('testing')}>
            <ErrorBoundary compact label="API Testing">
              <ApiTester prefill={testingPrefill} />
            </ErrorBoundary>
          </div>
          {graphVisited && (
            <div className={viewClass('graph')}>
              <ErrorBoundary
                compact
                label="Graph"
                onReset={() => setGraphAttempt((attempt) => attempt + 1)}
              >
                <Suspense
                  fallback={
                    <p className="px-6 py-10 text-sm text-slate-300" role="status">
                      Loading the Graph view…
                    </p>
                  }
                >
                  <GraphView active={tab === 'graph'} onOpenEndpoint={handleSourceSelect} />
                </Suspense>
              </ErrorBoundary>
            </div>
          )}
          <div className={viewClass('flow')}>
            <ErrorBoundary compact label="Flow Tracer">
              <FlowTracer active={tab === 'flow'} />
            </ErrorBoundary>
          </div>
          <div className={viewClass('chat')}>
            <ErrorBoundary compact label="AI Chat">
              <AiChat
                key={chatResetKey}
                pendingQuestion={pendingQuestion}
                onPendingConsumed={() => setPendingQuestion(null)}
                onNewChat={handleNewChat}
                onSourceSelect={handleSourceSelect}
                onSourceTest={handleSourceTest}
              />
            </ErrorBoundary>
          </div>
        </main>
        <MobileTabBar tab={tab} onTab={handleTab} />
      </div>
      {settingsOpen && (
        <LlmSettingsDialog onClose={() => setSettingsOpen(false)} />
      )}
    </div>
  )
}
