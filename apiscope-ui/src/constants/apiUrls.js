/**
 * URLs for the APIScope backend API.
 *
 * The API base is derived from the page URL so the UI works under a
 * servlet context path: served from /ctx/apiscope/, API calls go to
 * /ctx/apiscope/api/* and host-app endpoint calls to /ctx/api/*.
 * Served from anywhere else (e.g. the Vite dev server root) it falls
 * back to /apiscope. VITE_API_BASE_URL still overrides the prefix at
 * build time (see .env.example).
 */
const OVERRIDE = import.meta.env.VITE_API_BASE_URL

function deriveAppBasePath() {
  if (typeof window === 'undefined') return ''
  const match = window.location.pathname.match(/^(.*)\/apiscope(?:\/.*)?$/)
  return match ? match[1] : ''
}

/** Context path prefix ('' at server root, '/ctx' under a context). */
export const APP_BASE_PATH = OVERRIDE ?? deriveAppBasePath()

const API_BASE = `${APP_BASE_PATH}/apiscope/api`

/** Prefixes a host-app endpoint path (e.g. /api/users) with the context. */
export const withAppBase = (path) =>
  path?.startsWith('/') ? `${APP_BASE_PATH}${path}` : path

export const STATUS_URL           = `${API_BASE}/status`
export const CHAT_STREAM_URL      = `${API_BASE}/chat/stream`
export const ENDPOINTS_URL        = `${API_BASE}/endpoints`
export const ENDPOINT_METRICS_URL = `${API_BASE}/endpoint-metrics`
export const REINDEX_URL          = `${API_BASE}/admin/reindex`
export const FLOW_EXECUTE_URL     = `${API_BASE}/flow/execute`
export const flowTraceUrl = (traceId) =>
  `${API_BASE}/flow/trace/${encodeURIComponent(traceId)}`
export const distributedTraceUrl = (traceId) =>
  `${API_BASE}/flow/traces/${encodeURIComponent(traceId)}`
export const TESTING_EXECUTE_URL   = `${API_BASE}/testing/execute`
export const TESTING_MOCK_DATA_URL = `${API_BASE}/testing/mock-data`
export const llmModelsUrl = (provider) =>
  `${API_BASE}/llm/models?provider=${encodeURIComponent(provider)}`
export const LLM_MODELS_URL = `${API_BASE}/llm/models`
export const LLM_CONFIG_URL = `${API_BASE}/llm/config`
export const llmConfigSideUrl = (side) => `${API_BASE}/llm/config/${side}`
export const llmConfigClearUrl = (side) => `${API_BASE}/llm/config/${side}/clear`
export const LLM_USAGE_URL = `${API_BASE}/llm/usage`
export const LLM_USAGE_RESET_URL = `${API_BASE}/llm/usage/reset`

// Graph view (topology / beans / database / traffic). All GET, JSON.
export const graphTopologyUrl = (windowMinutes) =>
  `${API_BASE}/graph/topology?windowMinutes=${encodeURIComponent(windowMinutes)}`
export const graphNodeUrl = (service, windowMinutes) =>
  `${API_BASE}/graph/node?service=${encodeURIComponent(service)}` +
  `&windowMinutes=${encodeURIComponent(windowMinutes)}`
export const graphEdgeTracesUrl = (source, target, windowMinutes) =>
  `${API_BASE}/graph/edge-traces?source=${encodeURIComponent(source)}` +
  `&target=${encodeURIComponent(target)}&windowMinutes=${encodeURIComponent(windowMinutes)}`
export const GRAPH_BEANS_URL = `${API_BASE}/graph/beans`
export const GRAPH_DATABASE_URL = `${API_BASE}/graph/database`
export const graphTrafficUrl = (windowMinutes) =>
  `${API_BASE}/graph/traffic?windowMinutes=${encodeURIComponent(windowMinutes)}`
