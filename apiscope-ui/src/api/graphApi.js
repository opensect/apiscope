import { apiClient } from './client'
import { LIMITS } from '../constants/config'
import {
  GRAPH_BEANS_URL,
  GRAPH_DATABASE_URL,
  graphEdgeTracesUrl,
  graphNodeUrl,
  graphTopologyUrl,
  graphTrafficUrl,
} from '../constants/apiUrls'

/**
 * Graph view API (all GET, JSON). Every call goes through apiClient, so
 * failures throw an Error carrying .status (404 = tracing/graph not
 * enabled, 403 = loopback guard) or .kind === 'network' — the views turn
 * those into plain-English explanations with a Retry button.
 *
 * Payloads are normalised defensively: list fields the contract promises
 * are guaranteed to be arrays, so a partial/older backend degrades to an
 * empty graph instead of crashing a component.
 */

function asArray(value) {
  return Array.isArray(value) ? value.filter((item) => item && typeof item === 'object') : []
}

function asObject(data, what) {
  if (!data || typeof data !== 'object' || Array.isArray(data)) {
    const error = new Error(`The ${what} endpoint returned an unexpected response.`)
    error.data = data
    throw error
  }
  return data
}

/** Service topology for a time window: nodes, edges, refresh cadence. */
export async function fetchTopology(windowMinutes, signal) {
  const { data } = await apiClient(graphTopologyUrl(windowMinutes), { signal, timeoutMs: LIMITS.graphRequestTimeoutMs })
  const body = asObject(data, 'graph topology')
  return {
    ...body,
    windowOptionsMinutes:
      Array.isArray(body.windowOptionsMinutes) &&
      body.windowOptionsMinutes.some((value) => typeof value === 'number')
        ? body.windowOptionsMinutes.filter((value) => typeof value === 'number')
        : [5, 15, 60, 360],
    nodes: asArray(body.nodes),
    edges: asArray(body.edges).map((edge) => ({ ...edge, operations: asArray(edge.operations) })),
    warnings: Array.isArray(body.warnings) ? body.warnings : [],
  }
}

/** Detail for one service node: operations + recent traces. */
export async function fetchGraphNode(service, windowMinutes, signal) {
  const { data } = await apiClient(graphNodeUrl(service, windowMinutes), { signal, timeoutMs: LIMITS.graphRequestTimeoutMs })
  const body = asObject(data, 'graph node')
  return {
    ...body,
    operations: asArray(body.operations),
    recentTraces: asArray(body.recentTraces),
  }
}

/** Recent traces that travelled one edge (source -> target). */
export async function fetchEdgeTraces(source, target, windowMinutes, signal) {
  const { data } = await apiClient(graphEdgeTracesUrl(source, target, windowMinutes), { signal, timeoutMs: LIMITS.graphRequestTimeoutMs })
  const body = asObject(data, 'graph edge traces')
  return { ...body, traces: asArray(body.traces) }
}

/** Spring bean dependency graph, grouped by layer. */
export async function fetchBeans(signal) {
  const { data } = await apiClient(GRAPH_BEANS_URL, { signal, timeoutMs: LIMITS.graphRequestTimeoutMs })
  const body = asObject(data, 'graph beans')
  const nodes = asArray(body.nodes).map((node) => ({
    ...node,
    endpoints: asArray(node.endpoints),
  }))
  return {
    ...body,
    nodes,
    edges: asArray(body.edges),
    // Backend reports truncation via flag + warnings only; total/returned
    // stay null when not sent so the UI never invents "X of X".
    totalBeans: typeof body.totalBeans === 'number' ? body.totalBeans : null,
    returnedBeans:
      typeof body.returnedBeans === 'number' ? body.returnedBeans : null,
    warnings: Array.isArray(body.warnings) ? body.warnings : [],
  }
}

/** Database schema graph: tables, columns, relations, linked endpoints. */
export async function fetchDatabase(signal) {
  const { data } = await apiClient(GRAPH_DATABASE_URL, { signal, timeoutMs: LIMITS.graphRequestTimeoutMs })
  const body = asObject(data, 'graph database')
  return {
    ...body,
    tables: asArray(body.tables).map((table) => ({
      ...table,
      // Backend names: name/entityClassName, column id/columnName.
      id: table.id ?? table.name,
      label: table.label ?? table.name,
      className: table.className ?? table.entityClassName,
      columns: asArray(table.columns).map((column) => ({
        ...column,
        name: column.columnName ?? column.name,
        primaryKey: column.primaryKey ?? column.id ?? false,
      })),
      relations: asArray(table.relations),
      linkedEndpoints: asArray(table.linkedEndpoints),
    })),
    warnings: Array.isArray(body.warnings) ? body.warnings : [],
  }
}

/** Per-endpoint traffic buckets for the heatmap + chart. */
export async function fetchTraffic(windowMinutes, signal) {
  const { data } = await apiClient(graphTrafficUrl(windowMinutes), { signal, timeoutMs: LIMITS.graphRequestTimeoutMs })
  const body = asObject(data, 'graph traffic')
  return {
    ...body,
    windowOptionsMinutes:
      Array.isArray(body.windowOptionsMinutes) &&
      body.windowOptionsMinutes.some((value) => typeof value === 'number')
        ? body.windowOptionsMinutes.filter((value) => typeof value === 'number')
        : null,
    endpoints: asArray(body.endpoints).map((endpoint) => ({
      ...endpoint,
      // Backend names: totalRequests/totalErrors.
      total: endpoint.total ?? endpoint.totalRequests ?? 0,
      errors: endpoint.errors ?? endpoint.totalErrors ?? 0,
      buckets: asArray(endpoint.buckets),
    })),
  }
}
