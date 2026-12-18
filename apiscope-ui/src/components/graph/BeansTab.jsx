import { useMemo, useState } from 'react'
import { MousePointerClick, RefreshCw, SearchX } from 'lucide-react'
import { SecondaryButton, StatePanel } from '../Notice'
import { fetchBeans } from '../../api/graphApi'
import { useGraphResource } from '../../hooks/graph/useGraphResource'
import GraphCanvas from './GraphCanvas'
import FullscreenRegion from './FullscreenRegion'
import { GraphSearch } from './GraphControls'
import { GraphErrorNotice, GraphErrorPanel, GraphLoading, GraphWarnings } from './GraphStates'
import BeanDetail from './BeanDetail'
import { formatAgo, layerColor } from './graphUtils'
import { useNow } from '../../hooks/graph/useNow'

const LAYERS = ['controller', 'service', 'repository', 'component', 'other']
const LEGEND = LAYERS.map((layer) => ({
  label: layer[0].toUpperCase() + layer.slice(1),
  color: layerColor(layer),
}))

/**
 * Beans tab: the Spring bean dependency graph, coloured by layer.
 * Search highlights matches, selecting a bean highlights its upstream
 * and downstream dependencies, and the detail panel lists both sides.
 */
export default function BeansTab({ active = true, onOpenEndpoint }) {
  const { data, loading, refreshing, error, reload } = useGraphResource(
    (signal) => fetchBeans(signal),
    'beans',
    { keepPrevious: true, active },
  )
  const now = useNow(5000, active)
  const [search, setSearch] = useState('')
  const [selectedId, setSelectedId] = useState(null)
  const [focusRequest, setFocusRequest] = useState(null)

  const beanById = useMemo(
    () => new Map((data?.nodes ?? []).map((bean) => [bean.id, bean])),
    [data],
  )
  const canvasNodes = useMemo(
    () =>
      (data?.nodes ?? []).map((bean) => ({
        id: bean.id,
        label: bean.label ?? bean.id,
        sublabel: bean.layer ?? null,
        meta: `${bean.layer ?? 'other'} · ${bean.className ?? bean.packageName ?? ''}`,
        kind: bean.layer,
        layer: bean.layer,
        shape: 'circle',
        color: layerColor(bean.layer),
        radius: bean.layer === 'controller' ? 17 : 14,
        glyph: (bean.label ?? bean.id ?? '?').slice(0, 1).toUpperCase(),
        ariaLabel: `${bean.label ?? bean.id}, ${bean.layer ?? 'other'} bean${bean.className ? `, ${bean.className}` : ''}`,
        data: bean,
      })),
    [data],
  )
  const canvasEdges = useMemo(
    () =>
      (data?.edges ?? []).map((edge, index) => ({
        id: edge.id ?? `bean-edge-${index}:${edge.source}->${edge.target}`,
        source: edge.source,
        target: edge.target,
        kind: edge.kind,
        meta: edge.kind ? `dependency (${edge.kind})` : 'dependency',
        ariaLabel: `${beanById.get(edge.source)?.label ?? edge.source} depends on ${beanById.get(edge.target)?.label ?? edge.target}`,
        data: edge,
      })),
    [data, beanById],
  )

  const selected = selectedId ? beanById.get(selectedId) : null
  const dependencies = useMemo(
    () =>
      selected
        ? (data?.edges ?? [])
            .filter((edge) => edge.source === selected.id)
            .map((edge) => beanById.get(edge.target))
            .filter(Boolean)
        : [],
    [data, selected, beanById],
  )
  const dependents = useMemo(
    () =>
      selected
        ? (data?.edges ?? [])
            .filter((edge) => edge.target === selected.id)
            .map((edge) => beanById.get(edge.source))
            .filter(Boolean)
        : [],
    [data, selected, beanById],
  )

  const jumpToBean = (bean) => {
    setSelectedId(bean.id)
    setFocusRequest({ id: bean.id, nonce: Date.now() })
  }

  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-wrap items-center gap-3">
        <GraphSearch
          label="beans-search"
          value={search}
          onChange={setSearch}
          placeholder="Search beans…"
        />
        <div className="ml-auto flex items-center gap-2">
          {data && (
            <p className="text-xs text-slate-400" role="status">
              {data.totalBeans != null
                ? `${data.returnedBeans ?? data.nodes.length} of ${data.totalBeans} beans`
                : `${data.nodes.length} beans shown${data.truncated ? ' (truncated — more exist)' : ''}`}
              {data.generatedAtEpochMs ? ` · loaded ${formatAgo(data.generatedAtEpochMs, now)}` : ''}
            </p>
          )}
          <SecondaryButton onClick={reload} disabled={loading || refreshing}>
            <RefreshCw size={14} className={refreshing ? 'animate-spin' : ''} aria-hidden="true" />
            Refresh
          </SecondaryButton>
        </div>
      </div>

      {loading && !data && <GraphLoading label="Loading the bean graph…" />}
      {error && !data && <GraphErrorPanel error={error} what="load the bean graph" onRetry={reload} />}
      {error && data && (
        <GraphErrorNotice error={error} what="refresh the bean graph" onRetry={reload} />
      )}
      {data && (
        <GraphWarnings
          warnings={data.warnings}
          truncated={data.truncated}
          truncatedText={
            data.totalBeans != null
              ? `Only ${data.returnedBeans ?? data.nodes.length} of ${data.totalBeans} beans are shown, so some dependencies may be missing. Search still covers the beans on screen.`
              : `The bean list was truncated to the ${data.nodes.length} beans shown, so some dependencies may be missing. Search still covers the beans on screen.`
          }
        />
      )}

      {data && data.nodes.length === 0 && (
        <StatePanel icon={SearchX} title="No beans to show">
          <p>
            APIScope did not find any Spring beans to draw. If your app uses component scanning,
            check that APIScope can see your application context, then refresh.
          </p>
        </StatePanel>
      )}

      {data && data.nodes.length > 0 && (
        <FullscreenRegion label="Bean dependencies">
          {({ isFullscreen }) => (
        <div
              className={`grid items-start gap-4 xl:grid-cols-[minmax(0,1fr)_370px] ${
                isFullscreen ? 'min-h-0 flex-1' : ''
              }`}
            >
          <GraphCanvas
            heightClass={isFullscreen ? 'h-[calc(100dvh-8.5rem)] min-h-[420px]' : 'h-[540px]'}
            active={active}
            nodes={canvasNodes}
            edges={canvasEdges}
            selectedId={selectedId}
            onSelectNode={(node) => setSelectedId(node.id)}
            onSelectEdge={(edge) => setSelectedId(edge.source)}
            onBackgroundClick={() => setSelectedId(null)}
            searchQuery={search}
            legendItems={LEGEND}
            ariaLabel="Spring bean dependency graph"
            focusRequest={focusRequest}
          />
          <div
              className={`min-w-0 ${
                isFullscreen ? 'xl:h-[calc(100dvh-8.5rem)]' : ''
              }`}
            >
            {selected ? (
              <BeanDetail
                bean={selected}
                dependencies={dependencies}
                dependents={dependents}
                onSelectBean={jumpToBean}
                onOpenEndpoint={onOpenEndpoint}
                onClose={() => setSelectedId(null)}
              />
            ) : (
              <StatePanel icon={MousePointerClick} title="Select a bean">
                <p>
                  Click a bean to see its class, layer, what it depends on and what uses it.
                  Selecting a bean highlights everything upstream and downstream of it; the rest
                  of the graph dims.
                </p>
              </StatePanel>
            )}
          </div>
        </div>
          )}
        </FullscreenRegion>
      )}
    </div>
  )
}
