import { ArrowRight, KeyRound } from 'lucide-react'
import { DetailHeading, DetailShell, EndpointLinks } from './DetailPanel'

/**
 * Detail for one database table: columns (type, primary key, nullable,
 * unique), relations to other tables (clickable), and endpoints linked
 * to the table — inferred links are labelled as inferred.
 */
export default function TableDetail({ table, knownTables, onSelectTable, onOpenEndpoint, onClose }) {
  return (
    <DetailShell
      title={table.label ?? table.id}
      subtitle={[table.entityName, table.className].filter(Boolean).join(' · ') || 'Table'}
      onClose={onClose}
    >
      <DetailHeading>Columns ({table.columns.length})</DetailHeading>
      {table.columns.length === 0 ? (
        <p className="text-sm text-slate-400">No column information was reported for this table.</p>
      ) : (
        <div className="scrollbar-thin overflow-x-auto rounded-lg border border-line">
          <table className="w-full text-left text-sm">
            <thead>
              <tr className="border-b border-line bg-ink-900 text-xs tracking-widest text-slate-400 uppercase">
                <th className="px-2.5 py-2 font-semibold">Column</th>
                <th className="px-2.5 py-2 font-semibold">Type</th>
                <th className="px-2.5 py-2 font-semibold">Rules</th>
              </tr>
            </thead>
            <tbody>
              {table.columns.map((column) => (
                <tr key={column.name} className="border-b border-line last:border-0">
                  <td className="px-2.5 py-2">
                    <span className="flex items-center gap-1.5 font-mono text-[13px] text-slate-100">
                      {column.primaryKey && (
                        <KeyRound size={13} className="shrink-0 text-amber-300" aria-hidden="true" />
                      )}
                      {column.name}
                      {column.primaryKey && <span className="sr-only">(primary key)</span>}
                    </span>
                  </td>
                  <td className="px-2.5 py-2 font-mono text-[13px] text-slate-300">
                    {column.type ?? '—'}
                    {column.length ? `(${column.length})` : ''}
                  </td>
                  <td className="px-2.5 py-2 text-xs text-slate-300">
                    {[
                      column.primaryKey && 'primary key',
                      column.unique && 'unique',
                      column.nullable === false ? 'not null' : column.nullable ? 'nullable' : null,
                    ]
                      .filter(Boolean)
                      .join(' · ') || '—'}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      <DetailHeading>Relations ({table.relations.length})</DetailHeading>
      {table.relations.length === 0 ? (
        <p className="text-sm text-slate-400">This table has no relations to other tables.</p>
      ) : (
        <ul className="flex flex-col gap-1.5">
          {table.relations.map((relation, index) => {
            const known = knownTables ? knownTables.has(relation.targetTable) : true
            return (
            <li key={`${relation.targetTable}-${relation.field}-${index}`}>
              <button
                type="button"
                disabled={!known}
                title={
                  known
                    ? undefined
                    : 'This table is not in the shown schema, so it cannot be opened'
                }
                onClick={() => onSelectTable(relation.targetTable)}
                className="flex w-full items-center gap-2 rounded-lg border border-line bg-ink-900 px-2.5 py-2 text-left transition-colors hover:border-violet-500/40 disabled:cursor-not-allowed disabled:opacity-60"
              >
                <span className="min-w-0 flex-1">
                  <span className="block truncate text-sm font-semibold text-slate-100">
                    {relation.targetTable}
                  </span>
                  <span className="block truncate text-xs text-slate-400">
                    {[
                      relation.kind,
                      relation.field && `via ${relation.field}`,
                      !known && 'not in the shown schema',
                    ]
                      .filter(Boolean)
                      .join(' · ')}
                  </span>
                </span>
                {known && (
                  <ArrowRight size={14} className="shrink-0 text-slate-500" aria-hidden="true" />
                )}
              </button>
            </li>
            )
          })}
        </ul>
      )}

      <DetailHeading>Linked endpoints</DetailHeading>
      <EndpointLinks
        endpoints={table.linkedEndpoints}
        onOpenEndpoint={onOpenEndpoint}
        emptyText="No endpoints are linked to this table."
      />
      {table.linkedEndpoints.some((endpoint) => endpoint.inferred) && (
        <p className="mt-2 text-xs leading-relaxed text-slate-400">
          Links marked “inferred” are APIScope’s best guess from the repository an endpoint
          uses — useful for orientation, not a guarantee the endpoint touches this table.
        </p>
      )}
    </DetailShell>
  )
}
