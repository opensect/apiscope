import { llmModelsUrl } from '../constants/apiUrls'
import { apiClient } from './client'
import { LIMITS } from '../constants/config'

/**
 * Fetches GET /apiscope/api/llm/models?provider=... — the models the
 * configured API key for that provider can use. Normalises defensively:
 * entries without a usable id are dropped, missing detail fields stay
 * null (never invented), capability/configured flags are strict booleans.
 * Failures throw via apiClient with the server's plain-English message
 * (missing key, rejected key, provider unreachable) plus .status/.kind.
 */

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

export async function fetchLlmModels(provider, signal) {
  const { data } = await apiClient(llmModelsUrl(provider), {
    signal,
    timeoutMs: LIMITS.modelsRequestTimeoutMs,
    headers: { Accept: 'application/json' },
  })
  if (!data || typeof data !== 'object' || !Array.isArray(data.models)) {
    throw new Error('The model list endpoint returned an unexpected response.')
  }
  return {
    provider: typeof data.provider === 'string' ? data.provider : provider,
    configuredChatModel:
      typeof data.configuredChatModel === 'string' ? data.configuredChatModel : null,
    configuredEmbeddingModel:
      typeof data.configuredEmbeddingModel === 'string'
        ? data.configuredEmbeddingModel
        : null,
    models: data.models.map(normalizeModel).filter(Boolean),
  }
}
