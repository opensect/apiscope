import { useRef, useState } from 'react'
import { Activity, Boxes, Database, Network, Workflow } from 'lucide-react'
import PageHeader from '../PageHeader'
import TopologyTab from './TopologyTab'
import RequestFlowTab from './RequestFlowTab'
import TrafficTab from './TrafficTab'
import BeansTab from './BeansTab'
import DatabaseTab from './DatabaseTab'

const TABS = [
  { id: 'topology', label: 'Topology', icon: Network, component: TopologyTab },
  { id: 'flow', label: 'Request Flow', icon: Workflow, component: RequestFlowTab },
  { id: 'traffic', label: 'Traffic', icon: Activity, component: TrafficTab },
  { id: 'beans', label: 'Beans', icon: Boxes, component: BeansTab },
  { id: 'database', label: 'Database', icon: Database, component: DatabaseTab },
]

/**
 * Graph view shell: five tabs (Topology, Request Flow, Traffic, Beans,
 * Database). Tabs load lazily on first visit and then stay mounted
 * (hidden) so selections, searches and a traced request survive
 * switching between them; hidden tabs get active=false and pause
 * polling/tickers/simulation. Full tablist keyboard support:
 * ArrowLeft/Right/Home/End with roving tabindex.
 */
export default function GraphView({ active = true, onOpenEndpoint }) {
  const [tab, setTab] = useState('topology')
  const [visited, setVisited] = useState(() => new Set(['topology']))
  const tabRefs = useRef({})

  const selectTab = (id, focus = false) => {
    setVisited((previous) => new Set(previous).add(id))
    setTab(id)
    if (focus) tabRefs.current[id]?.focus()
  }

  const onTabKeyDown = (event) => {
    const index = TABS.findIndex(({ id }) => id === tab)
    let next = null
    if (event.key === 'ArrowRight') next = TABS[(index + 1) % TABS.length]
    if (event.key === 'ArrowLeft')
      next = TABS[(index - 1 + TABS.length) % TABS.length]
    if (event.key === 'Home') next = TABS[0]
    if (event.key === 'End') next = TABS[TABS.length - 1]
    if (next) {
      event.preventDefault()
      selectTab(next.id, true)
    }
  }

  return (
    <div className="flex min-h-0 flex-1 flex-col bg-ink-900">
      <PageHeader
        icon={Network}
        title="Graph"
        description="See how your services, endpoints, beans and tables connect — and where traffic is flowing or failing"
      />
      <div
        role="tablist"
        aria-label="Graph views"
        onKeyDown={onTabKeyDown}
        className="scrollbar-thin flex shrink-0 gap-1.5 overflow-x-auto border-b border-line bg-ink-850/70 px-4 py-2.5 sm:px-6"
      >
        {TABS.map(({ id, label, icon: Icon }) => {
          const isActive = tab === id
          return (
            <button
              key={id}
              ref={(element) => {
                tabRefs.current[id] = element
              }}
              id={`graph-tab-${id}`}
              type="button"
              role="tab"
              aria-selected={isActive}
              aria-controls={`graph-panel-${id}`}
              tabIndex={isActive ? 0 : -1}
              onClick={() => selectTab(id)}
              className={`inline-flex shrink-0 items-center gap-2 rounded-lg border px-3 py-2 text-sm font-semibold transition-colors ${
                isActive
                  ? 'border-violet-500/50 bg-violet-600/20 text-white'
                  : 'border-transparent text-slate-300 hover:bg-white/5 hover:text-white'
              }`}
            >
              <Icon size={15} aria-hidden="true" />
              {label}
            </button>
          )
        })}
      </div>
      <div className="scrollbar-thin min-h-0 flex-1 overflow-y-auto px-4 py-4 sm:px-6">
        {TABS.filter(({ id }) => visited.has(id)).map(({ id, component: TabComponent }) => (
          <div
            key={id}
            id={`graph-panel-${id}`}
            role="tabpanel"
            aria-labelledby={`graph-tab-${id}`}
            className={tab === id ? '' : 'hidden'}
          >
            <TabComponent
              active={active && tab === id}
              onOpenEndpoint={onOpenEndpoint}
            />
          </div>
        ))}
      </div>
    </div>
  )
}
