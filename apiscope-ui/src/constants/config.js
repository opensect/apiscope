/**
 * Central frontend configuration: every limit, interval, header name and
 * backend property name the UI references lives here (API paths live in
 * apiUrls.js, provider names/env vars in providers.js). Values the backend
 * owns — which provider/model is in use, index state, counts — always come
 * from GET /apiscope/api/status, never from constants here.
 */

/** Timing / size limits used across views. */
export const LIMITS = {
  /** How often the shared status poller re-checks the backend. */
  statusPollMs: 10_000,
  /** Give up on a single status check after this long. */
  statusRequestTimeoutMs: 8_000,
  /** How often endpoint metrics badges refresh. */
  metricsPollMs: 30_000,
  /** Abandon a flow trace after this long with no step/done/error. */
  flowInactivityTimeoutMs: 30_000,
  /** Per-request timeout for metrics warm-up calls. */
  warmupRequestTimeoutMs: 5_000,
  /** Warm-up calls in flight at once (never the whole list at once). */
  warmupConcurrency: 5,
  /** Metrics badge requests in flight at once (shared cache queue). */
  metricsConcurrency: 6,
  /** Give up on one metrics badge request after this long. */
  metricsRequestTimeoutMs: 8_000,
  /** Consecutive status failures before the backend reads unreachable. */
  statusFailureThreshold: 3,
  /** Give up loading the endpoint list after this long. */
  endpointsRequestTimeoutMs: 15_000,
  /** Chat stream: give up after this long with no token/activity. */
  chatInactivityTimeoutMs: 120_000,
  /** Give up starting a flow trace / loading a trace after this long. */
  traceRequestTimeoutMs: 30_000,
  /** Give up on a graph request after this long. */
  graphRequestTimeoutMs: 30_000,
  /** Give up listing models (via the AI service) after this long. */
  modelsRequestTimeoutMs: 30_000,
  /** Give up on an AI settings/usage request after this long. */
  settingsRequestTimeoutMs: 30_000,
  /** API Testing send: the target endpoint may legitimately be slow. */
  testingExecuteTimeoutMs: 90_000,
  /** Mock-data generation waits on the AI service, so it gets longer. */
  mockDataTimeoutMs: 120_000,
  /** Reindex syncs documents to the AI service; allow several minutes. */
  reindexTimeoutMs: 300_000,
  /** Try It calls the host endpoint directly; allow slow endpoints. */
  tryItTimeoutMs: 60_000,
  /** Endpoint sub-nodes drawn per expanded topology service. */
  maxExpandedEndpointNodes: 60,
  /** Past chat turns (user + assistant pairs) sent as history. */
  chatHistoryTurns: 4,
  /** Per-message character cap when sending chat history. */
  chatHistoryContentChars: 2_000,
  /** API Testing session-history entries kept. */
  testerHistoryLimit: 20,
  /**
   * Largest API response body (characters) the JSON client will read.
   * Beyond this the body is cut off and the call fails in plain English
   * instead of holding an unbounded response in memory.
   */
  maxResponseBodyChars: 2_000_000,
  /**
   * Largest response body (characters) shown in Try It / Flow Tracer.
   * Longer bodies are cut off with a plain-English notice in the view.
   */
  maxDisplayedBodyChars: 200_000,
  /** Largest single chat message (characters) kept/sent by the UI. */
  maxChatMessageChars: 100_000,
  /** Flow steps retained per trace (most recent; earlier ones dropped). */
  maxFlowSteps: 500,
}

/** Backend configuration property names shown in fix-it guidance. */
export const CONFIG_PROPERTIES = {
  adminToken: 'apiscope.admin-token',
  aiServiceEnabled: 'apiscope.ai-service.enabled',
  aiServiceMode: 'apiscope.ai-service.mode',
  aiServiceBaseUrl: 'apiscope.ai-service.base-url',
  flowAllowRemoteAccess: 'apiscope.flow.allow-remote-access',
  tracingEnabled: 'apiscope.tracing.enabled',
  graphEnabled: 'apiscope.graph.enabled',
  allowRemoteAdmin: 'apiscope.security.allow-remote-admin',
}

/** Header the admin token is sent in for reindexing. */
export const ADMIN_TOKEN_HEADER = 'X-ApiScope-Admin-Token'
