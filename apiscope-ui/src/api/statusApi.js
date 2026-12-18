import { apiClient } from './client'
import { STATUS_URL } from '../constants/apiUrls'

const INDEX_STATES = new Set(['ready', 'indexing', 'failed', 'empty', 'unavailable'])
const PROVIDERS = new Set(['ollama', 'openai', 'groq', 'gemini'])
const PEER_STATES = new Set(['reachable', 'stale', 'unreachable', 'pending'])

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
    // Separate AI service: absent on older backends -> null (unknown).
    aiService:
      raw?.aiService && typeof raw.aiService === 'object'
        ? {
            enabled: raw.aiService.enabled === true,
            reachable: raw.aiService.reachable === true,
          }
        : null,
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
