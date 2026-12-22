package com.apiscope.core.status;

import com.apiscope.core.aiservice.AiServiceClient;
import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.peers.AggregatedEndpointRepository;
import com.apiscope.core.peers.PeerAggregationStatus;
import com.apiscope.core.peers.PeerConfig;
import com.apiscope.core.peers.PeerConfigParser;
import com.apiscope.core.scanner.EndpointRepository;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Set;

/**
 * Reports real backend/AI-service health so the web UI can show honest
 * state (and a plain-English failure reason) instead of guessing.
 *
 * <pre>
 * GET /apiscope/api/status
 * {
 *   "backend": "ok",
 *   "endpointsScanned": 42,
 *   "index": {
 *     "state": "ready" | "indexing" | "failed" | "empty" | "unavailable",
 *     "indexedDocuments": 42,
 *     "reindexInProgress": false,
 *     "lastError": "..." | null,
 *     "lastIndexedAt": "2026-12-16T05:37:04Z" | null
 *   },
 *   "llm": {
 *     "configured": true,
 *     "provider": "ollama" | "openai" | "groq" | "gemini" | null,
 *     "model": "llama-3.3-70b-versatile" | null,
 *     "apiKeyRequired": true,
 *     "apiKeyConfigured": true
 *   },
 *   "embedding": { ... same shape ... },
 *   "vectorStore": { "configured": true },
 *   "adminTokenRequired": false,
 *   "tracing": { "enabled": false, "serviceName": "payments", "peerCount": 1 },
 *   "peers": {
 *     "configured": true,
 *     "totalEndpoints": 12,
 *     "peers": [
 *       { "label": "billing", "state": "reachable",
 *         "endpointCount": 12, "lastFetchedAt": "2026-12-16T05:37:04Z" }
 *     ]
 *   },
 *   "localServiceName": "payments",
 *   "protection": { "mutatingEndpointsProtected": true,
 *                   "adminTokenConfigured": false,
 *                   "allowRemoteAdmin": false, "allowRemoteAccess": false },
 *   "aiService": { "enabled": true, "reachable": true,
 *                  "mode": "embedded", "state": "ready",
 *                  "message": null, "metrics": { ... } }
 * }
 * </pre>
 *
 * <p>The {@code index}, {@code llm}, {@code embedding} and
 * {@code vectorStore} blocks are sourced from the AI service's
 * {@code GET /internal/v1/index} (short timeout, briefly cached — see
 * {@code apiscope.ai-service.status-*}). When the service is down,
 * misconfigured or disabled they report {@code unavailable} /
 * not-configured with a plain-English {@code lastError}, while
 * {@code backend} stays {@code "ok"}: scanning, Explorer, API Testing,
 * Flow, tracing and graphs do not depend on it. Provider key values
 * are never returned, only whether one is configured.</p>
 *
 * <p>{@code endpointsScanned} is the aggregated local + peer count.
 * Peer state is {@code pending|reachable|stale|unreachable} with the
 * configured label or {@code peer-N}; peer URLs, host names and the
 * peer token are never returned, and {@code tracing.peerCount} counts
 * the effective (shared, else tracing) peers. Read-only and cheap;
 * excluded from rate limiting so the UI can poll it.</p>
 */
@RestController
@RequestMapping("/apiscope/api")
public class ApiScopeStatusController {

    private static final Set<String> INDEX_STATES =
            Set.of("ready", "indexing", "failed", "empty", "unavailable");
    /** Providers that need an API key (Ollama is local and keyless). */
    private static final Set<String> KEY_PROVIDERS =
            Set.of("openai", "groq", "gemini");

    private final EndpointRepository endpointRepository;
    private final AiServiceClient aiService;
    private final ApiScopeProperties properties;
    private final Environment environment;
    private final ObjectProvider<AggregatedEndpointRepository> aggregatedProvider;

    // Peer entries are static configuration; parsing them on every poll
    // would re-log invalid-entry warnings each time. Cached by value.
    private volatile List<String> cachedPeerEntries;
    private volatile List<PeerConfig> cachedPeerConfigs = List.of();

    @Autowired
    public ApiScopeStatusController(EndpointRepository endpointRepository,
                                    AiServiceClient aiService,
                                    ApiScopeProperties properties,
                                    Environment environment,
                                    ObjectProvider<AggregatedEndpointRepository> aggregatedProvider) {
        this.endpointRepository = endpointRepository;
        this.aiService          = aiService;
        this.properties         = properties;
        this.environment        = environment;
        this.aggregatedProvider = aggregatedProvider;
    }

    /** Compatibility constructor without the aggregated repository. */
    public ApiScopeStatusController(EndpointRepository endpointRepository,
                                    AiServiceClient aiService,
                                    ApiScopeProperties properties,
                                    Environment environment) {
        this(endpointRepository, aiService, properties, environment, null);
    }

    @GetMapping("/status")
    public ResponseEntity<ApiScopeStatusResponse> status() {
        var endpoints = endpointRepository.getScannedEndpoints();
        int endpointsScanned = endpoints == null ? 0 : endpoints.size();

        AiServiceClient.IndexSnapshot snapshot = aiService.indexSnapshot();
        JsonNode index = snapshot.reachable() ? snapshot.index() : null;
        String state = indexState(index);

        return ResponseEntity.ok(new ApiScopeStatusResponse(
                "ok",
                endpointsScanned,
                new ApiScopeStatusResponse.IndexStatus(
                        state,
                        index == null ? 0
                                : index.path("documentCount").asInt(0),
                        "indexing".equals(state),
                        index == null ? snapshot.error()
                                : textOrNull(index.get("error")),
                        index == null ? null
                                : textOrNull(index.get("lastIndexedAt"))),
                providerStatus(index == null ? null : index.get("chat")),
                providerStatus(index == null ? null : index.get("embedding")),
                // The index/vector store lives in the AI service: it is
                // "configured" exactly when that service answers. The
                // index state itself (empty/indexing/failed) is above.
                new ApiScopeStatusResponse.Configured(snapshot.reachable()),
                adminTokenRequired(),
                tracingStatus(),
                peersStatus(),
                localServiceName(),
                protectionStatus(),
                new ApiScopeStatusResponse.AiServiceStatus(
                        snapshot.enabled(), snapshot.reachable(),
                        snapshot.mode(), snapshot.state(),
                        snapshot.message(), aiService.metricsSnapshot())));
    }

    private static String indexState(JsonNode index) {
        if (index == null) return "unavailable";
        String state = textOrNull(index.get("state"));
        return state != null && INDEX_STATES.contains(state)
                ? state : "unavailable";
    }

    /**
     * One provider side ({@code chat} / {@code embedding}) from the AI
     * service: {@code {provider, model, configured, keyConfigured,
     * source}}. The service's own {@code configured} flag wins (it knows
     * about missing keys and chat-only embedding providers); the
     * provider+key rule is only a fallback for older services.
     */
    private static ApiScopeStatusResponse.ProviderStatus providerStatus(
            JsonNode side) {
        if (side == null || !side.isObject()) {
            return new ApiScopeStatusResponse.ProviderStatus(
                    false, null, null, false, false);
        }
        String provider = textOrNull(side.get("provider"));
        boolean keyRequired = provider != null
                && KEY_PROVIDERS.contains(provider);
        boolean keyConfigured = side.path("keyConfigured").asBoolean(false);
        boolean configured = side.has("configured")
                ? side.path("configured").asBoolean(false)
                : provider != null && (!keyRequired || keyConfigured);
        return new ApiScopeStatusResponse.ProviderStatus(configured,
                provider, textOrNull(side.get("model")),
                keyRequired, keyConfigured);
    }

    private static String textOrNull(JsonNode node) {
        return node != null && node.isTextual() && !node.asText().isBlank()
                ? node.asText() : null;
    }

    /** Parsed peer configs, cached until the configured entries change. */
    private List<PeerConfig> peerConfigs() {
        List<String> entries = properties.effectivePeers();
        if (entries.equals(cachedPeerEntries)) return cachedPeerConfigs;
        synchronized (this) {
            if (entries.equals(cachedPeerEntries)) return cachedPeerConfigs;
            List<PeerConfig> parsed = PeerConfigParser.parse(entries);
            cachedPeerConfigs = parsed;
            cachedPeerEntries = entries;
            return parsed;
        }
    }

    private ApiScopeStatusResponse.TracingStatus tracingStatus() {
        var tracing = properties.tracing();
        String serviceName = tracing.serviceName();
        if ((serviceName == null || serviceName.isBlank()) && environment != null) {
            serviceName = environment.getProperty("spring.application.name");
        }
        if (serviceName == null || serviceName.isBlank()) serviceName = "unknown-service";
        return new ApiScopeStatusResponse.TracingStatus(
                tracing.enabled(), serviceName,
                peerConfigs().size());
    }

    private ApiScopeStatusResponse.PeersStatus peersStatus() {
        AggregatedEndpointRepository aggregated = aggregated();
        PeerAggregationStatus snapshot = aggregated != null
                ? aggregated.peerStatus() : pendingPeers();
        List<ApiScopeStatusResponse.PeerStatus> peers = snapshot.peers().stream()
                .map(peer -> new ApiScopeStatusResponse.PeerStatus(
                        peer.label(), peer.state(), peer.endpointCount(),
                        peer.lastFetchedAt() == null
                                ? null : peer.lastFetchedAt().toString(),
                        peer.truncated()))
                .toList();
        return new ApiScopeStatusResponse.PeersStatus(
                snapshot.configured(), snapshot.totalEndpoints(), peers);
    }

    /** Configured peers as pending when no aggregated repository exists. */
    private PeerAggregationStatus pendingPeers() {
        var configs = peerConfigs();
        if (configs.isEmpty()) return PeerAggregationStatus.none();
        return new PeerAggregationStatus(true, 0, configs.stream()
                .map(config -> new PeerAggregationStatus.PeerInfo(
                        config.displayLabel(), "pending", 0, null))
                .toList());
    }

    private String localServiceName() {
        AggregatedEndpointRepository aggregated = aggregated();
        if (aggregated != null) return aggregated.localServiceName();
        String configured = environment == null ? null
                : environment.getProperty("spring.application.name");
        if (configured != null && !configured.isBlank()) return configured.trim();
        String tracing = properties.tracing().serviceName();
        return tracing == null || tracing.isBlank() ? "local" : tracing.trim();
    }

    private AggregatedEndpointRepository aggregated() {
        if (aggregatedProvider == null) return null;
        try {
            return aggregatedProvider.getIfAvailable();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private ApiScopeStatusResponse.ProtectionStatus protectionStatus() {
        boolean allowRemoteAdmin = properties.security().allowRemoteAdmin();
        boolean allowRemoteAccess = false;
        if (environment != null) {
            try {
                allowRemoteAccess = Binder.get(environment)
                        .bind("apiscope.flow.allow-remote-access", Bindable.of(Boolean.class))
                        .orElse(false);
            } catch (RuntimeException ex) {
                allowRemoteAccess = false;
            }
        }
        boolean anyGroupProtected = !allowRemoteAdmin || !allowRemoteAccess;
        return new ApiScopeStatusResponse.ProtectionStatus(
                anyGroupProtected,
                adminTokenConfigured(), allowRemoteAdmin, allowRemoteAccess);
    }

    private boolean adminTokenConfigured() {
        return properties.adminToken() != null
                && !properties.adminToken().isBlank();
    }

    /**
     * Whether a remote, unauthenticated caller can be required to
     * present the admin token: one is configured and at least one
     * protected group has not been opted out of. (Loopback and
     * logged-in callers never need it; the field name is kept for
     * the existing UI contract.)
     */
    private boolean adminTokenRequired() {
        boolean allowRemoteAdmin = properties.security().allowRemoteAdmin();
        boolean allowRemoteAccess = false;
        if (environment != null) {
            try {
                allowRemoteAccess = Binder.get(environment)
                        .bind("apiscope.flow.allow-remote-access",
                                Bindable.of(Boolean.class))
                        .orElse(false);
            } catch (RuntimeException ex) {
                allowRemoteAccess = false;
            }
        }
        return adminTokenConfigured()
                && (!allowRemoteAdmin || !allowRemoteAccess);
    }

}
