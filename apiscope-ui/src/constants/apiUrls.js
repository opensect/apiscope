/**
 * URLs for the APIScope backend API.
 *
 * Override the base URL at build time by setting VITE_API_BASE_URL in your
 * environment file (see .env.example). Defaults to '' so requests go to the
 * same origin that served this UI — in development the Vite proxy forwards
 * /apiscope/api/* to the running Spring Boot app.
 */
const BASE_URL = import.meta.env.VITE_API_BASE_URL ?? ''

export const STATUS_URL           = `${BASE_URL}/apiscope/api/status`
export const CHAT_STREAM_URL      = `${BASE_URL}/apiscope/api/chat/stream`
export const ENDPOINTS_URL        = `${BASE_URL}/apiscope/api/endpoints`
export const ENDPOINT_METRICS_URL = `${BASE_URL}/apiscope/api/endpoint-metrics`
export const REINDEX_URL          = `${BASE_URL}/apiscope/api/admin/reindex`
export const FLOW_EXECUTE_URL     = `${BASE_URL}/apiscope/api/flow/execute`
export const flowTraceUrl = (traceId) =>
  `${BASE_URL}/apiscope/api/flow/trace/${encodeURIComponent(traceId)}`
export const distributedTraceUrl = (traceId) =>
  `${BASE_URL}/apiscope/api/flow/traces/${encodeURIComponent(traceId)}`
export const TESTING_EXECUTE_URL   = `${BASE_URL}/apiscope/api/testing/execute`
export const TESTING_MOCK_DATA_URL = `${BASE_URL}/apiscope/api/testing/mock-data`
export const llmModelsUrl = (provider) =>
  `${BASE_URL}/apiscope/api/llm/models?provider=${encodeURIComponent(provider)}`
