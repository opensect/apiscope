import { useState } from 'react'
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
 * switching between them. Endpoint clicks anywhere in the graph call
 * onOpenEndpoint({ method, path }), which the app wires to the API
 * Explorer focus handler.
 */
export default function GraphView({ onOpenEndpoint }) {
  const [tab, setTab] = useState('topology')
  const [visited, setVisited] = useState(() => new Set(['topology']))

  const selectTab = (id) => {
    setVisited((previous) => new Set(previous).add(id))
    setTab(id)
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
        className="scrollbar-thin flex shrink-0 gap-1.5 overflow-x-auto border-b border-line bg-ink-850/70 px-4 py-2.5 sm:px-6"
      >
        {TABS.map(({ id, label, icon: Icon }) => {
          const active = tab === id
          return (
            <button
              key={id}
              type="button"
              role="tab"
              aria-selected={active}
              onClick={() => selectTab(id)}
              className={`inline-flex shrink-0 items-center gap-2 rounded-lg border px-3 py-2 text-sm font-semibold transition-colors ${
                active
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
          <div key={id} role="tabpanel" aria-label={id} className={tab === id ? '' : 'hidden'}>
            <TabComponent onOpenEndpoint={onOpenEndpoint} />
          </div>
        ))}
      </div>
    </div>
  )
}
