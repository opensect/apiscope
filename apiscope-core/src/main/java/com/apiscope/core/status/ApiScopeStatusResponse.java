package com.apiscope.core.status;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Map;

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
                                     ProtectionStatus protection,
                                     AiServiceStatus aiService) {

    public ApiScopeStatusResponse {
        peers = peers == null ? PeersStatus.none() : peers;
        localServiceName = localServiceName == null || localServiceName.isBlank()
                ? "local" : localServiceName.trim();
        protection = protection == null ? ProtectionStatus.protectedDefault() : protection;
        aiService = aiService == null
                ? new AiServiceStatus(true, false, "embedded",
                        "unavailable", null, Map.of()) : aiService;
    }

    /**
     * The Python AI service: {@code enabled} mirrors the effective mode,
     * {@code mode} is embedded|external|disabled, {@code state} is
     * starting|ready|unavailable|external|disabled, {@code message} is a
     * plain-English operator hint (never a secret), and {@code metrics}
     * carries bounded call counters + circuit-breaker state.
     */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record AiServiceStatus(boolean enabled, boolean reachable,
                                  String mode, String state, String message,
                                  Map<String, Object> metrics) {
        public AiServiceStatus {
            mode = mode == null ? "external" : mode;
            state = state == null
                    ? (reachable ? "external" : "unavailable") : state;
            metrics = metrics == null ? Map.of() : Map.copyOf(metrics);
        }

        /** Compatibility constructor predating mode/state/metrics. */
        public AiServiceStatus(boolean enabled, boolean reachable) {
            this(enabled, reachable, enabled ? "external" : "disabled",
                    enabled ? (reachable ? "external" : "unavailable")
                            : "disabled", null, Map.of());
        }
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
                             String lastFetchedAt, boolean truncated) {

        /** Compatibility constructor predating the truncation flag. */
        public PeerStatus(String label, String state, int endpointCount,
                          String lastFetchedAt) {
            this(label, state, endpointCount, lastFetchedAt, false);
        }
    }

    /**
     * Default-protection state for mutating/costly endpoints. The token
     * itself is never included — only whether one is configured and
     * whether the scoped remote opt-outs are on.
     * {@code mutatingEndpointsProtected} is true while at least one
     * protected group still requires loopback, the admin token or a
     * login (false only when both opt-outs are on).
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
     * Chat ({@code llm}) or embedding side, as reported by the AI
     * service: provider is {@code ollama|openai|groq|gemini} or
     * {@code null} when none is configured there / the service is down;
     * model is the selected model or {@code null}. Key values are never
     * included — only whether one is configured.
     */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ProviderStatus(boolean configured, String provider, String model,
                                 boolean apiKeyRequired, boolean apiKeyConfigured) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Configured(boolean configured) {}
}
