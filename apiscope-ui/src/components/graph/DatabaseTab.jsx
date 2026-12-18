import { useMemo, useState } from 'react'
import { Database, MousePointerClick, RefreshCw, SearchX } from 'lucide-react'
import { SecondaryButton, StatePanel } from '../Notice'
import { fetchDatabase } from '../../api/graphApi'
import { useGraphResource } from '../../hooks/graph/useGraphResource'
import { useNow } from '../../hooks/graph/useNow'
import GraphCanvas from './GraphCanvas'
import FullscreenRegion from './FullscreenRegion'
import { GraphSearch } from './GraphControls'
import { GraphErrorNotice, GraphErrorPanel, GraphLoading, GraphWarnings } from './GraphStates'
import TableDetail from './TableDetail'
import { formatAgo, kindColor, truncateLabel } from './graphUtils'

const LEGEND = [{ label: 'Table', color: kindColor('table'), shape: 'rect' }]

/**
 * Database tab: tables as nodes, relations as labelled edges. Clicking a
 * table shows its columns, relations and linked endpoints. When the
 * backend has no schema to show, the reason it gave is displayed.
 */
export default function DatabaseTab({ active = true, onOpenEndpoint }) {
  const { data, loading, refreshing, error, reload } = useGraphResource(
    (signal) => fetchDatabase(signal),
    'database',
    { keepPrevious: true, active },
  )
  const now = useNow(5000, active)
  const [search, setSearch] = useState('')
  const [selectedId, setSelectedId] = useState(null)
  const [focusRequest, setFocusRequest] = useState(null)

  const tables = useMemo(() => data?.tables ?? [], [data])
  const tableByKey = useMemo(() => {
    const map = new Map()
    for (const table of tables) {
      map.set(table.id, table)
      if (table.label) map.set(table.label, table)
    }
    return map
  }, [tables])

  const canvasNodes = useMemo(
    () =>
      tables.map((table) => ({
        id: table.id,
        label: table.label ?? table.id,
        sublabel: `${table.columns.length} column${table.columns.length === 1 ? '' : 's'}`,
        meta: `${table.entityName ?? 'table'} · ${table.columns.length} columns · ${table.relations.length} relations`,
        kind: 'table',
        shape: 'rect',
        color: kindColor('table'),
        radius: 20,
        glyph: (table.label ?? table.id ?? '?').slice(0, 1).toUpperCase(),
        ariaLabel: `Table ${table.label ?? table.id}, ${table.columns.length} columns, ${table.relations.length} relations`,
        data: table,
      })),
    [tables],
  )
  const canvasEdges = useMemo(() => {
    const edges = []
    for (const table of tables) {
      table.relations.forEach((relation, index) => {
        const target = tableByKey.get(relation.targetTable)
        if (!target) return
        edges.push({
          id: `relation:${table.id}->${target.id}:${relation.field ?? index}`,
          source: table.id,
          target: target.id,
          kind: 'relation',
          label: truncateLabel(
            [relation.kind, relation.field].filter(Boolean).join(' · '),
            28,
          ),
          meta: [relation.kind, relation.field && `via ${relation.field}`]
            .filter(Boolean)
            .join(' · '),
          ariaLabel: `${table.label ?? table.id} relates to ${target.label ?? target.id}${relation.kind ? ` (${relation.kind})` : ''}${relation.field ? ` via ${relation.field}` : ''}`,
          data: relation,
        })
      })
    }
    return edges
  }, [tables, tableByKey])

  const selected = selectedId ? tables.find((table) => table.id === selectedId) : null
  const missingRelationCount = tables.reduce(
    (count, table) =>
      count +
      table.relations.filter((relation) => !tableByKey.has(relation.targetTable))
        .length,
    0,
  )

  const jumpToTable = (targetTable) => {
    const table = tableByKey.get(targetTable)
    if (!table) return
    setSelectedId(table.id)
    setFocusRequest({ id: table.id, nonce: Date.now() })
  }

  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-wrap items-center gap-3">
        <GraphSearch
          label="database-search"
          value={search}
          onChange={setSearch}
          placeholder="Search tables…"
        />
        <div className="ml-auto flex items-center gap-2">
          {data?.generatedAtEpochMs && (
            <p className="text-xs text-slate-400" role="status">
              {tables.length} table{tables.length === 1 ? '' : 's'} · loaded{' '}
              {formatAgo(data.generatedAtEpochMs, now)}
            </p>
          )}
          <SecondaryButton onClick={reload} disabled={loading || refreshing}>
            <RefreshCw size={14} className={refreshing ? 'animate-spin' : ''} aria-hidden="true" />
            Refresh
          </SecondaryButton>
        </div>
      </div>

      {loading && !data && <GraphLoading label="Loading the database schema…" />}
      {error && !data && (
        <GraphErrorPanel error={error} what="load the database schema" onRetry={reload} />
      )}
      {error && data && (
        <GraphErrorNotice error={error} what="refresh the database schema" onRetry={reload} />
      )}
      {data && <GraphWarnings warnings={data.warnings} truncated={data.truncated} />}
      {missingRelationCount > 0 && (
        <GraphWarnings
          warnings={[
            `${missingRelationCount} relation${missingRelationCount === 1 ? '' : 's'} point to tables ` +
              'that are not in the shown schema, so no edge is drawn for ' +
              'them. They are listed (disabled) in each table’s detail.',
          ]}
        />
      )}

      {data && data.available === false && (
        <StatePanel icon={Database} title="No database schema available">
          <p>
            {data.reason ||
              'APIScope could not read a database schema from this app. If your app uses JPA/Hibernate, check that the entity manager is configured and the entities are on the classpath, then refresh.'}
          </p>
        </StatePanel>
      )}

      {data && data.available !== false && tables.length === 0 && (
        <StatePanel icon={SearchX} title="No tables found">
          <p>
            The schema was readable but contains no tables APIScope can show. If your entities
            live in another module, check they are on this app’s classpath, then refresh.
          </p>
        </StatePanel>
      )}

      {data && data.available !== false && tables.length > 0 && (
        <FullscreenRegion label="Database schema">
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
            ariaLabel="Database schema graph"
            focusRequest={focusRequest}
          />
          <div
              className={`min-w-0 ${
                isFullscreen ? 'xl:h-[calc(100dvh-8.5rem)]' : ''
              }`}
            >
            {selected ? (
              <TableDetail
                table={selected}
                knownTables={tableByKey}
                onSelectTable={jumpToTable}
                onOpenEndpoint={onOpenEndpoint}
                onClose={() => setSelectedId(null)}
              />
            ) : (
              <StatePanel icon={MousePointerClick} title="Select a table">
                <p>
                  Click a table to see its columns, primary keys, relations and the endpoints
                  linked to it. Relation labels show the kind and field, for example
                  “ManyToOne · customer”.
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
