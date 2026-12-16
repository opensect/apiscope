import { Suspense, lazy, useCallback, useRef, useState } from 'react'
import { MobileTabBar, MobileTopBar, Sidebar } from './components/AppShell'
import StatusStrip from './components/StatusStrip'
import AiChat from './components/AiChat'
import ApiExplorer from './components/ApiExplorer'
import FlowTracer from './components/FlowTracer'
import ApiTester from './components/ApiTester'
// The Graph view (and d3-force) load on first visit only, so the initial
// bundle every other view pays for stays lean.
const GraphView = lazy(() => import('./components/graph/GraphView'))

export default function App() {
  const [tab, setTab] = useState('explorer')
  // { text, nonce } — the nonce makes asking about the same endpoint twice
  // in a row work, and lets AiChat ignore a question it already consumed.
  const [pendingQuestion, setPendingQuestion] = useState(null)
  const [chatResetKey, setChatResetKey] = useState(0)
  // Cross-view navigation from chat source chips: { method, path, nonce }
  const [explorerFocus, setExplorerFocus] = useState(null)
  const [testingPrefill, setTestingPrefill] = useState(null)
  // Graph mounts lazily on first visit, then stays mounted (hidden) so
  // its tabs keep their state when jumping to the Explorer and back.
  const [graphVisited, setGraphVisited] = useState(false)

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

  return (
    <div className="flex h-dvh overflow-hidden bg-ink-900 text-slate-100">
      <a
        href="#apiscope-main"
        className="sr-only focus:not-sr-only focus:absolute focus:top-2 focus:left-2 focus:z-50 focus:rounded-lg focus:bg-violet-600 focus:px-3 focus:py-2 focus:text-sm focus:font-semibold focus:text-white"
      >
        Skip to content
      </a>
      <Sidebar tab={tab} onTab={handleTab} onNewChat={handleNewChat} />

      <div className="flex min-w-0 flex-1 flex-col overflow-hidden">
        <MobileTopBar onNewChat={handleNewChat} />
        <StatusStrip />
        <main id="apiscope-main" className="flex min-h-0 flex-1 flex-col overflow-hidden">
          {tab === 'explorer' && (
            <ApiExplorer
              onAskAI={handleAskAI}
              focusEndpoint={explorerFocus}
              onFocusConsumed={() => setExplorerFocus(null)}
            />
          )}
          {/* Chat and API Testing stay mounted (hidden) so following a
              source chip and coming back keeps the conversation, the
              filled form and the session history. */}
          <div className={tab === 'testing' ? 'flex min-h-0 flex-1 flex-col' : 'hidden'}>
            <ApiTester prefill={testingPrefill} />
          </div>
          {graphVisited && (
            <div className={tab === 'graph' ? 'flex min-h-0 flex-1 flex-col' : 'hidden'}>
              <Suspense
                fallback={
                  <p className="px-6 py-10 text-sm text-slate-300" role="status">
                    Loading the Graph view…
                  </p>
                }
              >
                <GraphView onOpenEndpoint={handleSourceSelect} />
              </Suspense>
            </div>
          )}
          {tab === 'flow' && <FlowTracer />}
          <div className={tab === 'chat' ? 'flex min-h-0 flex-1 flex-col' : 'hidden'}>
            <AiChat
              key={chatResetKey}
              pendingQuestion={pendingQuestion}
              onPendingConsumed={() => setPendingQuestion(null)}
              onNewChat={handleNewChat}
              onSourceSelect={handleSourceSelect}
              onSourceTest={handleSourceTest}
            />
          </div>
        </main>
        <MobileTabBar tab={tab} onTab={handleTab} />
      </div>
    </div>
  )
}
