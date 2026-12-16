package com.apiscope.core.status;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Status endpoint response DTO — the exact JSON contract the UI polls.
 * Kept separate from {@link ApiScopeStatusController} (which only gathers
 * state) so the wire shape has one small, obvious home.
 *
 * <p>{@code @JsonInclude(ALWAYS)} keeps nullable keys ({@code model},
 * {@code lastError}, {@code lastIndexedAt}) present even if the host app
 * configures Jackson to omit nulls globally.</p>
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record ApiScopeStatusResponse(String backend,
                                     int endpointsScanned,
                                     IndexStatus index,
                                     ProviderStatus llm,
                                     ProviderStatus embedding,
                                     Configured vectorStore,
                                     boolean adminTokenRequired,
                                     TracingStatus tracing) {

    /** Compatibility constructor predating the tracing status field. */
    public ApiScopeStatusResponse(String backend, int endpointsScanned, IndexStatus index,
                                  ProviderStatus llm, ProviderStatus embedding,
                                  Configured vectorStore, boolean adminTokenRequired) {
        this(backend, endpointsScanned, index, llm, embedding, vectorStore,
                adminTokenRequired, new TracingStatus(false, "unknown-service", 0));
    }

    /** Distributed tracing state. Peer URLs/token are never included. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record TracingStatus(boolean enabled, String serviceName, int peerCount) {}

    /** Index state: {@code ready|indexing|failed|empty|unavailable}. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record IndexStatus(String state,
                              int indexedDocuments,
                              boolean reindexInProgress,
                              String lastError,
                              String lastIndexedAt) {}

    /**
     * Chat ({@code llm}) or embedding side: provider is
     * {@code ollama|openai|groq|gemini|host}; model is the selected/default
     * model or {@code null} for host/invalid. Key values are never included.
     */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ProviderStatus(boolean configured, String provider, String model,
                                 boolean apiKeyRequired, boolean apiKeyConfigured) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Configured(boolean configured) {}
}
