import {
  LLM_CONFIG_URL,
  LLM_MODELS_URL,
  LLM_USAGE_RESET_URL,
  LLM_USAGE_URL,
  llmConfigClearUrl,
  llmConfigSideUrl,
} from '../constants/apiUrls'
import { ADMIN_TOKEN_HEADER, LIMITS } from '../constants/config'
import { apiClient } from './client'

/**
 * LLM settings API: runtime provider/model/key configuration, model
 * listing with an entered key, and usage counters.
 *
 * Keys travel only in protected POST bodies — never in URLs — and are
 * never returned by the backend (only apiKeyConfigured booleans), so
 * nothing here can leak a stored key into the UI. Responses are
 * normalised defensively; failures throw via apiClient with the
 * server's plain-English message plus .status/.kind (403 = admin
 * token needed, handled by the dialog's token prompt).
 */

function adminHeaders(adminToken) {
  return adminToken ? { [ADMIN_TOKEN_HEADER]: adminToken } : {}
}

function normalizeSide(raw) {
  if (!raw || typeof raw !== 'object') return null
  return {
    provider: typeof raw.provider === 'string' ? raw.provider : null,
    model: typeof raw.model === 'string' ? raw.model : null,
    apiKeyRequired: raw.apiKeyRequired === true,
    apiKeyConfigured: raw.apiKeyConfigured === true,
    configured: raw.configured === true,
    // AI service config sources: runtime (set from this UI) |
    // environment (AI service env vars) | none (not configured).
    source: ['runtime', 'environment', 'none'].includes(raw.source)
      ? raw.source
      : 'none',
    problem: typeof raw.problem === 'string' ? raw.problem : null,
  }
}

function normalizeProvider(raw) {
  if (!raw || typeof raw.provider !== 'string' || !raw.provider) return null
  return {
    provider: raw.provider,
    supportsEmbedding: raw.supportsEmbedding === true,
    apiKeyRequired: raw.apiKeyRequired === true,
    apiKeyEnvVar: typeof raw.apiKeyEnvVar === 'string' ? raw.apiKeyEnvVar : null,
    defaultChatModel:
      typeof raw.defaultChatModel === 'string' ? raw.defaultChatModel : null,
    defaultEmbeddingModel:
      typeof raw.defaultEmbeddingModel === 'string'
        ? raw.defaultEmbeddingModel
        : null,
    clientAvailable: raw.clientAvailable === true,
    dependency: typeof raw.dependency === 'string' ? raw.dependency : null,
  }
}

export async function fetchLlmConfig(signal) {
  const { data } = await apiClient(LLM_CONFIG_URL, {
    signal,
    timeoutMs: LIMITS.settingsRequestTimeoutMs,
    headers: { Accept: 'application/json' },
  })
  if (!data || typeof data !== 'object') {
    throw new Error('The LLM settings endpoint returned an unexpected response.')
  }
  return {
    runtimeConfigEnabled: data.runtimeConfigEnabled !== false,
    chat: normalizeSide(data.chat),
    embedding: normalizeSide(data.embedding),
    providers: Array.isArray(data.providers)
      ? data.providers.map(normalizeProvider).filter(Boolean)
      : [],
  }
}

/** Applies one side ('chat' | 'embedding'); blank key keeps the configured key. */
export async function applyLlmConfig(side, { provider, model, apiKey }, adminToken) {
  const { data } = await apiClient(llmConfigSideUrl(side), {
    method: 'POST',
    timeoutMs: LIMITS.settingsRequestTimeoutMs,
    headers: adminHeaders(adminToken),
    body: JSON.stringify({
      provider,
      model: model?.trim() ? model.trim() : null,
      apiKey: apiKey?.trim() ? apiKey.trim() : null,
    }),
  })
  return {
    side: normalizeSide(data?.side),
    message: typeof data?.message === 'string' ? data.message : 'Saved.',
    reindexTriggered: data?.reindexTriggered === true,
  }
}

export async function clearLlmConfig(side, adminToken) {
  const { data } = await apiClient(llmConfigClearUrl(side), {
    method: 'POST',
    timeoutMs: LIMITS.settingsRequestTimeoutMs,
    headers: adminHeaders(adminToken),
  })
  return {
    side: normalizeSide(data?.side),
    message: typeof data?.message === 'string' ? data.message : 'Cleared.',
    reindexTriggered: data?.reindexTriggered === true,
  }
}

function normalizeModel(raw) {
  if (!raw || typeof raw.id !== 'string' || !raw.id) return null
  return {
    id: raw.id,
    displayName:
      typeof raw.displayName === 'string' && raw.displayName ? raw.displayName : raw.id,
    description:
      typeof raw.description === 'string' && raw.description ? raw.description : null,
    inputTokenLimit:
      typeof raw.inputTokenLimit === 'number' ? raw.inputTokenLimit : null,
    outputTokenLimit:
      typeof raw.outputTokenLimit === 'number' ? raw.outputTokenLimit : null,
    supportedMethods: Array.isArray(raw.supportedMethods)
      ? raw.supportedMethods.filter((method) => typeof method === 'string')
      : [],
    chat: raw.chat === true,
    embedding: raw.embedding === true,
    configuredChat: raw.configuredChat === true,
    configuredEmbedding: raw.configuredEmbedding === true,
  }
}

/**
 * Lists models for a provider using the key currently entered in the
 * form (may be blank to use the configured key). Protected POST: the
 * key is never placed in a URL and is not stored by the backend.
 */
export async function fetchModelsWithKey(provider, apiKey, adminToken) {
  const { data } = await apiClient(LLM_MODELS_URL, {
    method: 'POST',
    timeoutMs: LIMITS.modelsRequestTimeoutMs,
    headers: adminHeaders(adminToken),
    body: JSON.stringify({
      provider,
      apiKey: apiKey?.trim() ? apiKey.trim() : null,
    }),
  })
  if (!data || typeof data !== 'object' || !Array.isArray(data.models)) {
    throw new Error('The model list endpoint returned an unexpected response.')
  }
  return {
    provider: typeof data.provider === 'string' ? data.provider : provider,
    models: data.models.map(normalizeModel).filter(Boolean),
  }
}

function normalizeUsageEntry(raw) {
  if (!raw || typeof raw !== 'object') return null
  const number = (value) => (typeof value === 'number' ? value : null)
  return {
    provider: typeof raw.provider === 'string' ? raw.provider : 'unknown',
    model: typeof raw.model === 'string' ? raw.model : 'unknown',
    capability: typeof raw.capability === 'string' ? raw.capability : 'chat',
    requests: number(raw.requests) ?? 0,
    successes: number(raw.successes) ?? 0,
    errors: number(raw.errors) ?? 0,
    tokenReports: number(raw.tokenReports) ?? 0,
    promptTokens: number(raw.promptTokens),
    completionTokens: number(raw.completionTokens),
    totalTokens: number(raw.totalTokens),
    lastUsedAt: typeof raw.lastUsedAt === 'string' ? raw.lastUsedAt : null,
  }
}

function normalizeUsage(data) {
  return {
    since: typeof data?.since === 'string' ? data.since : null,
    entries: Array.isArray(data?.entries)
      ? data.entries.map(normalizeUsageEntry).filter(Boolean)
      : [],
  }
}

export async function fetchLlmUsage(signal) {
  const { data } = await apiClient(LLM_USAGE_URL, {
    signal,
    timeoutMs: LIMITS.settingsRequestTimeoutMs,
    headers: { Accept: 'application/json' },
  })
  return normalizeUsage(data)
}

export async function resetLlmUsage(adminToken) {
  const { data } = await apiClient(LLM_USAGE_RESET_URL, {
    method: 'POST',
    timeoutMs: LIMITS.settingsRequestTimeoutMs,
    headers: adminHeaders(adminToken),
  })
  return normalizeUsage(data?.usage)
}
