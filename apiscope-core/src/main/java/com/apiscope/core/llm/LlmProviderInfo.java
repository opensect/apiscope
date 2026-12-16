package com.apiscope.core.llm;

/**
 * Provider identity for the status endpoint, registered as a bean by the
 * starter's provider auto-configuration so core never depends on provider
 * classes. Contains no API keys and no base URLs.
 *
 * <p>When no such bean exists (core used without the starter, or no provider
 * selected), the status endpoint falls back to {@link #host()}:
 * provider {@code "host"}, model {@code null}, no API key required or
 * configured by APIScope — the host app owns its own LLM wiring.</p>
 */
public record LlmProviderInfo(Side chat, Side embedding) {

    /** One side: {@code provider} is {@code ollama|openai|groq|gemini|host}. */
    public record Side(String provider, String model,
                       boolean apiKeyRequired, boolean apiKeyConfigured) {}

    /** Fallback when APIScope did not select a provider. */
    public static LlmProviderInfo host() {
        Side host = new Side("host", null, false, false);
        return new LlmProviderInfo(host, host);
    }
}
