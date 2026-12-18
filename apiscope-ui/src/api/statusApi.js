import { apiClient } from './client'
import { STATUS_URL } from '../constants/apiUrls'

const INDEX_STATES = new Set(['ready', 'indexing', 'failed', 'empty', 'unavailable'])
const PROVIDERS = new Set(['ollama', 'openai', 'groq', 'gemini'])
const PEER_STATES = new Set(['reachable', 'stale', 'unreachable', 'pending'])
const AI_SERVICE_MODES = new Set(['embedded', 'external', 'disabled'])
const AI_SERVICE_STATES = new Set([
  'starting', 'ready', 'unavailable', 'external', 'disabled',
])

/**
 * Normalises one provider block (llm / embedding). Defensive against older
 * backends: a missing block is "unknown" (configured: null), an unknown
 * provider name becomes null, and no model name is ever invented. There
 * is no host-configured provider any more — providers live in the AI
 * service.
 */
function normalizeProvider(raw) {
  if (!raw || typeof raw !== 'object') {
    return {
      configured: null,
      provider: null,
      model: null,
      apiKeyRequired: false,
      apiKeyConfigured: false,
    }
  }
  const configured = raw.configured === true
  return {
    configured,
    provider: PROVIDERS.has(raw.provider) ? raw.provider : null,
    model: typeof raw.model === 'string' && raw.model ? raw.model : null,
    apiKeyRequired: raw.apiKeyRequired === true,
    apiKeyConfigured: raw.apiKeyConfigured === true,
  }
}

function normalizePeers(raw) {
  if (!raw || typeof raw !== 'object') return null
  const peers = Array.isArray(raw.peers)
    ? raw.peers
        .filter((peer) => peer && typeof peer === 'object')
        .map((peer) => ({
          label: typeof peer.label === 'string' && peer.label ? peer.label : 'peer',
          state: PEER_STATES.has(peer.state) ? peer.state : 'unreachable',
          endpointCount:
            typeof peer.endpointCount === 'number' ? peer.endpointCount : 0,
          lastFetchedAt:
            typeof peer.lastFetchedAt === 'string' ? peer.lastFetchedAt : null,
        }))
    : []
  return {
    configured: raw.configured === true || peers.length > 0,
    totalEndpoints:
      typeof raw.totalEndpoints === 'number' ? raw.totalEndpoints : null,
    peers,
  }
}

function normalizeProtection(raw, adminTokenRequired) {
  if (!raw || typeof raw !== 'object') return null
  return {
    mutatingEndpointsProtected: raw.mutatingEndpointsProtected === true,
    adminTokenConfigured:
      raw.adminTokenConfigured === true || adminTokenRequired,
    allowRemoteAdmin: raw.allowRemoteAdmin === true,
    allowRemoteAccess: raw.allowRemoteAccess === true,
  }
}

/**
 * Normalises the aiService block. Absent on older backends -> null
 * (unknown, AI features are not blocked on a guess). Newer backends add
 * mode/state/message next to enabled/reachable; each is validated on
 * its own, so an older or partial payload degrades field by field:
 * unknown mode/state/message become null, never invented values.
 *
 * Contradictory fields resolve the way the UI must behave: disabled
 * configuration wins over everything, a reachable service is usable
 * whatever a stale state says, and 'starting'/'unavailable' only
 * survive while the service is enabled and not yet reachable. The
 * shared status poll re-fetches this block, so a 'starting' state
 * clears by itself once the embedded service answers.
 */
function normalizeAiService(raw) {
  if (!raw || typeof raw !== 'object') return null
  const enabled = raw.enabled === true
  const reachable = raw.reachable === true
  const mode = AI_SERVICE_MODES.has(raw.mode) ? raw.mode : null
  const reportedState = AI_SERVICE_STATES.has(raw.state) ? raw.state : null
  const message =
    typeof raw.message === 'string' && raw.message.trim()
      ? raw.message.trim()
      : null
  let state
  if (mode === 'disabled' || !enabled) {
    state = 'disabled'
  } else if (reachable) {
    state = mode === 'external' ? 'external' : 'ready'
  } else if (reportedState === 'starting' || reportedState === 'unavailable') {
    state = reportedState
  } else if (reportedState === 'disabled') {
    state = 'disabled'
  } else if (reportedState == null && mode == null) {
    // Older backend: no mode/state to report, keep them null so the
    // copy layer can tell legacy payloads from partial new ones.
    state = null
  } else {
    state = 'unavailable'
  }
  return { enabled, reachable, mode, state, message }
}

/**
 * Normalises the /status payload into the shape the UI relies on, so a
 * missing or unexpected field degrades to "unknown/unavailable" instead of
 * crashing a component.
 */
function normalizeStatus(raw) {
  const index = raw?.index ?? {}
  return {
    backend: typeof raw?.backend === 'string' ? raw.backend : 'ok',
    endpointsScanned:
      typeof raw?.endpointsScanned === 'number' ? raw.endpointsScanned : null,
    index: {
      state: INDEX_STATES.has(index.state) ? index.state : 'unavailable',
      indexedDocuments:
        typeof index.indexedDocuments === 'number' ? index.indexedDocuments : null,
      reindexInProgress: index.reindexInProgress === true,
      lastError: typeof index.lastError === 'string' && index.lastError ? index.lastError : null,
      lastIndexedAt: typeof index.lastIndexedAt === 'string' ? index.lastIndexedAt : null,
    },
    llm: normalizeProvider(raw?.llm),
    embedding: normalizeProvider(raw?.embedding),
    vectorStore: { configured: raw?.vectorStore?.configured === true },
    aiService: normalizeAiService(raw?.aiService),
    adminTokenRequired: raw?.adminTokenRequired === true,
    localServiceName:
      typeof raw?.localServiceName === 'string' && raw.localServiceName
        ? raw.localServiceName
        : null,
    peers: normalizePeers(raw?.peers),
    protection: normalizeProtection(
      raw?.protection,
      raw?.adminTokenRequired === true,
    ),
    // Absent on older backends → null (strip shows nothing for tracing).
    tracing:
      raw?.tracing && typeof raw.tracing === 'object'
        ? {
            enabled: raw.tracing.enabled === true,
            serviceName:
              typeof raw.tracing.serviceName === 'string' && raw.tracing.serviceName
                ? raw.tracing.serviceName
                : null,
            peerCount:
              typeof raw.tracing.peerCount === 'number' ? raw.tracing.peerCount : null,
          }
        : null,
  }
}

/**
 * Fetches GET /apiscope/api/status.
 * Throws an Error with .status (HTTP failures) or .kind 'network'.
 * The caller (StatusProvider) owns the timeout/abort signal.
 *
 * @param {AbortSignal} [signal]
 */
export async function fetchStatus(signal) {
  const { data, status } = await apiClient(STATUS_URL, {
    signal,
    headers: { Accept: 'application/json' },
  })
  if (!data || typeof data !== 'object') {
    const error = new Error('The status endpoint returned an unexpected response.')
    error.status = status
    error.data = data
    throw error
  }
  return normalizeStatus(data)
}
