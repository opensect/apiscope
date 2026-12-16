/**
 * Plain-English labels for the chat / embedding provider status.
 *
 * A provider config from GET /apiscope/api/status looks like:
 *   { configured, provider: 'ollama'|'openai'|'groq'|'gemini'|'host'|null,
 *     model: string|null, apiKeyRequired, apiKeyConfigured }
 * `configured` may be null when an older backend does not report that part
 * at all (unknown — not the same as "not configured").
 * The status payload never contains a key value, and the UI never shows one.
 */

export const PROVIDER_LABELS = {
  ollama: 'Ollama',
  openai: 'OpenAI',
  groq: 'Groq',
  gemini: 'Gemini',
  host: 'host-configured',
}

export const PROVIDER_API_KEY_ENV = {
  openai: 'OPENAI_API_KEY',
  groq: 'GROQ_API_KEY',
  gemini: 'GEMINI_API_KEY',
}

/** "Ollama / OpenAI / Groq / Gemini" — derived from the one mapping above. */
export const PROVIDER_NAMES_TEXT = Object.entries(PROVIDER_LABELS)
  .filter(([key]) => key !== 'host')
  .map(([, label]) => label)
  .join(' / ')

export function providerLabel(provider) {
  return PROVIDER_LABELS[provider] ?? null
}

/**
 * Short value for a status-strip item, e.g. "Groq · llama-3.3-70b-versatile",
 * "Ollama · nomic-embed-text", "host-configured", "Not configured".
 */
export function describeProvider(config) {
  if (!config || config.configured === null) return 'Unknown'
  if (!config.configured) {
    const label = providerLabel(config.provider)
    return label && config.provider !== 'host'
      ? `${label} selected, not ready`
      : 'Not configured'
  }
  if (config.provider === 'host' || !config.provider) {
    return config.model ? `host-configured · ${config.model}` : 'host-configured'
  }
  const label = providerLabel(config.provider)
  return config.model ? `${label} · ${config.model}` : label
}

/** True when a cloud provider is selected but its API key is missing. */
export function missingApiKey(config) {
  return Boolean(
    config &&
      config.provider &&
      config.provider !== 'host' &&
      config.provider !== 'ollama' &&
      config.apiKeyRequired &&
      !config.apiKeyConfigured,
  )
}

/**
 * Fix-it sentence for a missing API key, naming the exact environment
 * variable. Pass `property` (CONFIG_PROPERTIES.llmApiKey for chat) to also name
 * the configuration property; omit it where the property is not known.
 */
export function apiKeyFix(config, property) {
  const label = providerLabel(config.provider) ?? 'The selected provider'
  const envVar = PROVIDER_API_KEY_ENV[config.provider]
  if (envVar && property) {
    return (
      `${label} is selected but no API key is set — set ${envVar} ` +
      `(or ${property}) and restart the app.`
    )
  }
  if (envVar) {
    return `${label} is selected but no API key is set — set ${envVar} and restart the app.`
  }
  return property
    ? `${label} is selected but no API key is set — set ${property} and restart the app.`
    : `${label} is selected but no API key is set — configure one and restart the app.`
}
