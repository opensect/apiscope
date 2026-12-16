package com.apiscope.core.status;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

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
                                     TracingStatus tracing,
                                     PeersStatus peers,
                                     String localServiceName,
                                     ProtectionStatus protection) {

    public ApiScopeStatusResponse {
        peers = peers == null ? PeersStatus.none() : peers;
        localServiceName = localServiceName == null || localServiceName.isBlank()
                ? "local" : localServiceName.trim();
        protection = protection == null ? ProtectionStatus.protectedDefault() : protection;
    }

    /** Compatibility constructor predating protection status. */
    public ApiScopeStatusResponse(String backend, int endpointsScanned, IndexStatus index,
                                  ProviderStatus llm, ProviderStatus embedding,
                                  Configured vectorStore, boolean adminTokenRequired,
                                  TracingStatus tracing, PeersStatus peers,
                                  String localServiceName) {
        this(backend, endpointsScanned, index, llm, embedding, vectorStore,
                adminTokenRequired, tracing, peers, localServiceName,
                ProtectionStatus.protectedDefault());
    }

    /** Compatibility constructor predating peer aggregation status. */
    public ApiScopeStatusResponse(String backend, int endpointsScanned, IndexStatus index,
                                  ProviderStatus llm, ProviderStatus embedding,
                                  Configured vectorStore, boolean adminTokenRequired,
                                  TracingStatus tracing) {
        this(backend, endpointsScanned, index, llm, embedding, vectorStore,
                adminTokenRequired, tracing, PeersStatus.none(), "local");
    }

    /** Compatibility constructor predating the tracing status field. */
    public ApiScopeStatusResponse(String backend, int endpointsScanned, IndexStatus index,
                                  ProviderStatus llm, ProviderStatus embedding,
                                  Configured vectorStore, boolean adminTokenRequired) {
        this(backend, endpointsScanned, index, llm, embedding, vectorStore,
                adminTokenRequired, new TracingStatus(false, "unknown-service", 0));
    }

    /**
     * Peer aggregation state. {@code configured} says whether any valid
     * peer is configured; {@code totalEndpoints} is the number of
     * endpoints peers currently contribute (last-known counts included);
     * {@code endpointsScanned} at the top level is the aggregated
     * local + peer count. Peer URLs, host names and the peer token are
     * never included.
     */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record PeersStatus(boolean configured, int totalEndpoints,
                              List<PeerStatus> peers) {

        public PeersStatus {
            peers = peers == null ? List.of() : List.copyOf(peers);
        }

        public static PeersStatus none() {
            return new PeersStatus(false, 0, List.of());
        }
    }

    /**
     * One peer: configured label or {@code peer-N}; state is
     * {@code pending|reachable|stale|unreachable}; {@code lastFetchedAt}
     * is the last successful fetch (ISO instant) or null.
     */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record PeerStatus(String label, String state, int endpointCount,
                             String lastFetchedAt) {}

    /**
     * Default-protection state for mutating/costly endpoints. The token
     * itself is never included — only whether one is configured and
     * whether the scoped remote opt-outs are on.
     * {@code mutatingEndpointsProtected} is true only when neither
     * opt-out is enabled.
     */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ProtectionStatus(boolean mutatingEndpointsProtected,
                                   boolean adminTokenConfigured,
                                   boolean allowRemoteAdmin,
                                   boolean allowRemoteAccess) {
        public static ProtectionStatus protectedDefault() {
            return new ProtectionStatus(true, false, false, false);
        }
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
