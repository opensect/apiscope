/**
 * Plain-English labels for the chat / embedding provider status.
 *
 * A provider config from GET /apiscope/api/status looks like:
 *   { configured, provider: 'ollama'|'openai'|'groq'|'gemini'|null,
 *     model: string|null, apiKeyRequired, apiKeyConfigured }
 * `configured` may be null when an older backend does not report that part
 * at all (unknown — not the same as "not configured").
 * The status payload never contains a key value, and the UI never shows one.
 */

const PROVIDER_LABELS = {
  ollama: 'Ollama',
  openai: 'OpenAI',
  groq: 'Groq',
  gemini: 'Gemini',
}

const PROVIDER_API_KEY_ENV = {
  openai: 'OPENAI_API_KEY',
  groq: 'GROQ_API_KEY',
  gemini: 'GEMINI_API_KEY',
}

/** "Ollama / OpenAI / Groq / Gemini" — derived from the one mapping above. */
export const PROVIDER_NAMES_TEXT = Object.values(PROVIDER_LABELS).join(' / ')

export function providerLabel(provider) {
  return PROVIDER_LABELS[provider] ?? null
}

/**
 * Short value for a status-strip item, e.g. "Groq · llama-3.3-70b-versatile",
 * "Ollama · nomic-embed-text", "Not configured".
 */
export function describeProvider(config) {
  if (!config || config.configured === null) return 'Unknown'
  if (!config.configured) {
    const label = providerLabel(config.provider)
    return label ? `${label} selected, not ready` : 'Not configured'
  }
  if (!config.provider) {
    return config.model ? `Configured · ${config.model}` : 'Configured'
  }
  const label = providerLabel(config.provider)
  return config.model ? `${label} · ${config.model}` : label
}

/** True when a cloud provider is selected but its API key is missing. */
export function missingApiKey(config) {
  return Boolean(
    config &&
      config.provider &&
      config.provider !== 'ollama' &&
      config.apiKeyRequired &&
      !config.apiKeyConfigured,
  )
}

/**
 * Fix-it sentence for a missing API key. Keys live in the AI service
 * (its environment, or entered in the LLM settings dialog) — never in
 * this Java app's properties.
 */
export function apiKeyFix(config) {
  const label = providerLabel(config.provider) ?? 'The selected provider'
  const envVar = PROVIDER_API_KEY_ENV[config.provider]
  return envVar
    ? `${label} is selected but no API key is set — set ${envVar} for ` +
        'the AI service, or enter a key in the LLM settings (gear icon).'
    : `${label} is selected but no API key is set — enter one in the ` +
        'LLM settings (gear icon).'
}
