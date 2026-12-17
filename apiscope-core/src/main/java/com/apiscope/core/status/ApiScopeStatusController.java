package com.apiscope.core.status;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.ingestor.ApiDocumentIngestor;
import com.apiscope.core.llm.ApiscopeEmbeddingModel;
import com.apiscope.core.llm.LlmProviderInfo;
import com.apiscope.core.llm.RuntimeLlmConfig;
import com.apiscope.core.peers.AggregatedEndpointRepository;
import com.apiscope.core.peers.PeerAggregationStatus;
import com.apiscope.core.peers.PeerConfig;
import com.apiscope.core.peers.PeerConfigParser;
import com.apiscope.core.port.LlmPort;
import com.apiscope.core.scanner.EndpointRepository;
import org.springframework.ai.vectorstore.VectorStore;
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

/**
 * Reports real backend/index health so the web UI can show honest state
 * (and a plain-English failure reason) instead of guessing.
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
 *     "lastError": "Embedding failed — is the embedding model reachable? (ConnectException)" | null,
 *     "lastIndexedAt": "2026-12-16T05:37:04Z" | null
 *   },
 *   "llm": {
 *     "configured": true,
 *     "provider": "ollama" | "openai" | "groq" | "gemini" | "host",
 *     "model": "llama-3.3-70b-versatile" | null,
 *     "apiKeyRequired": true,
 *     "apiKeyConfigured": true
 *   },
 *   "embedding": {
 *     "configured": true,
 *     "provider": "ollama" | "openai" | "groq" | "gemini" | "host",
 *     "model": "nomic-embed-text" | null,
 *     "apiKeyRequired": false,
 *     "apiKeyConfigured": false
 *   },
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
 *                   "allowRemoteAdmin": false, "allowRemoteAccess": false }
 * }
 * </pre>
 *
 * <p>State derivation, in order: {@code unavailable} when no
 * {@link VectorStore} bean exists; {@code indexing} while an ingest/reindex
 * is running; {@code ready} when ingestion succeeded (or was verified
 * up-to-date) with documents indexed — a later failed reindex keeps
 * {@code ready} (the old index still serves) with {@code lastError} set;
 * {@code failed} when nothing is ingested and the last attempt failed;
 * otherwise {@code empty} (scan not done yet, or zero endpoints found).</p>
 *
 * <p>Provider identity comes from the {@link LlmProviderInfo} bean the
 * starter registers for an explicitly selected provider
 * ({@code apiscope.llm.provider}); without it both sides report
 * {@code provider="host"}, {@code model=null}, and no API key
 * required/configured by APIScope. A selected cloud provider with a missing
 * key reports {@code configured=false}, its provider name, the
 * selected/default model, {@code apiKeyRequired=true},
 * {@code apiKeyConfigured=false}. {@code llm.configured} means an
 * {@link LlmPort} bean exists; {@code embedding.configured} means APIScope's
 * embedding model or a vector store exists. API key values are never
 * returned.</p>
 *
 * <p>{@code endpointsScanned} is the aggregated local + peer count.
 * Peer state is {@code pending|reachable|stale|unreachable} with the
 * configured label or {@code peer-N}; peer URLs, host names and the peer
 * token are never returned, and {@code tracing.peerCount} counts the
 * effective (shared, else tracing) peers.</p>
 *
 * <p>{@code lastError} is a short plain-English summary recorded by the
 * ingestor at the failure site — never a raw exception message, stack trace,
 * file path, URL, or secret. Read-only and cheap; excluded from rate
 * limiting so the UI can poll it.</p>
 */
@RestController
@RequestMapping("/apiscope/api")
public class ApiScopeStatusController {

    private final EndpointRepository endpointRepository;
    private final ApiDocumentIngestor ingestor;
    private final ObjectProvider<LlmPort> llmProvider;
    private final ObjectProvider<VectorStore> vectorStoreProvider;
    private final ObjectProvider<LlmProviderInfo> providerInfoProvider;
    private final ObjectProvider<ApiscopeEmbeddingModel> embeddingModelProvider;
    private final ApiScopeProperties properties;
    private final Environment environment;
    private final ObjectProvider<AggregatedEndpointRepository> aggregatedProvider;
    private final ObjectProvider<RuntimeLlmConfig> runtimeConfigProvider;

    // Peer entries are static configuration; parsing them on every poll
    // would re-log invalid-entry warnings each time. Cached by value.
    private volatile List<String> cachedPeerEntries;
    private volatile List<PeerConfig> cachedPeerConfigs = List.of();

    @Autowired
    public ApiScopeStatusController(EndpointRepository endpointRepository,
                                    ApiDocumentIngestor ingestor,
                                    ObjectProvider<LlmPort> llmProvider,
                                    ObjectProvider<VectorStore> vectorStoreProvider,
                                    ObjectProvider<LlmProviderInfo> providerInfoProvider,
                                    ObjectProvider<ApiscopeEmbeddingModel> embeddingModelProvider,
                                    ApiScopeProperties properties,
                                    Environment environment,
                                    ObjectProvider<AggregatedEndpointRepository> aggregatedProvider,
                                    ObjectProvider<RuntimeLlmConfig> runtimeConfigProvider) {
        this.endpointRepository    = endpointRepository;
        this.ingestor              = ingestor;
        this.llmProvider           = llmProvider;
        this.vectorStoreProvider   = vectorStoreProvider;
        this.providerInfoProvider  = providerInfoProvider;
        this.embeddingModelProvider  = embeddingModelProvider;
        this.properties            = properties;
        this.environment           = environment;
        this.aggregatedProvider    = aggregatedProvider;
        this.runtimeConfigProvider = runtimeConfigProvider;
    }

    /** Compatibility constructor without runtime LLM configuration. */
    public ApiScopeStatusController(EndpointRepository endpointRepository,
                                    ApiDocumentIngestor ingestor,
                                    ObjectProvider<LlmPort> llmProvider,
                                    ObjectProvider<VectorStore> vectorStoreProvider,
                                    ObjectProvider<LlmProviderInfo> providerInfoProvider,
                                    ObjectProvider<ApiscopeEmbeddingModel> embeddingModelProvider,
                                    ApiScopeProperties properties,
                                    Environment environment,
                                    ObjectProvider<AggregatedEndpointRepository> aggregatedProvider) {
        this(endpointRepository, ingestor, llmProvider, vectorStoreProvider,
                providerInfoProvider, embeddingModelProvider, properties,
                environment, aggregatedProvider, null);
    }

    /** Compatibility constructor without the aggregated repository. */
    public ApiScopeStatusController(EndpointRepository endpointRepository,
                                    ApiDocumentIngestor ingestor,
                                    ObjectProvider<LlmPort> llmProvider,
                                    ObjectProvider<VectorStore> vectorStoreProvider,
                                    ObjectProvider<LlmProviderInfo> providerInfoProvider,
                                    ObjectProvider<ApiscopeEmbeddingModel> embeddingModelProvider,
                                    ApiScopeProperties properties,
                                    Environment environment) {
        this(endpointRepository, ingestor, llmProvider, vectorStoreProvider,
                providerInfoProvider, embeddingModelProvider, properties,
                environment, null);
    }

    /** Compatibility constructor without environment (service name from properties only). */
    public ApiScopeStatusController(EndpointRepository endpointRepository,
                                    ApiDocumentIngestor ingestor,
                                    ObjectProvider<LlmPort> llmProvider,
                                    ObjectProvider<VectorStore> vectorStoreProvider,
                                    ObjectProvider<LlmProviderInfo> providerInfoProvider,
                                    ObjectProvider<ApiscopeEmbeddingModel> embeddingModelProvider,
                                    ApiScopeProperties properties) {
        this(endpointRepository, ingestor, llmProvider, vectorStoreProvider,
                providerInfoProvider, embeddingModelProvider, properties, null);
    }

    @GetMapping("/status")
    public ResponseEntity<ApiScopeStatusResponse> status() {
        var endpoints = endpointRepository.getScannedEndpoints();
        int endpointsScanned = endpoints == null ? 0 : endpoints.size();

        ApiDocumentIngestor.IngestStatus ingest = ingestor.ingestStatus();
        boolean vectorStoreConfigured = beanPresent(vectorStoreProvider);
        RuntimeLlmConfig runtime = runtimeConfig();
        boolean llmConfigured = runtime != null
                ? runtime.chatConfigured(beanPresent(llmProvider))
                : beanPresent(llmProvider);
        boolean embeddingConfigured = runtime != null
                ? runtime.embeddingConfigured()
                : beanPresent(embeddingModelProvider) || vectorStoreConfigured;
        LlmProviderInfo info = runtime != null
                ? runtime.effectiveInfo() : providerInfo();

        return ResponseEntity.ok(new ApiScopeStatusResponse(
                "ok",
                endpointsScanned,
                new ApiScopeStatusResponse.IndexStatus(
                        deriveState(vectorStoreConfigured, ingest),
                        ingest.indexedDocuments(),
                        ingest.inProgress(),
                        ingest.lastError(),
                        ingest.lastIndexedAt() == null
                                ? null : ingest.lastIndexedAt().toString()),
                new ApiScopeStatusResponse.ProviderStatus(llmConfigured,
                        info.chat().provider(), info.chat().model(),
                        info.chat().apiKeyRequired(), info.chat().apiKeyConfigured()),
                new ApiScopeStatusResponse.ProviderStatus(embeddingConfigured,
                        info.embedding().provider(), info.embedding().model(),
                        info.embedding().apiKeyRequired(),
                        info.embedding().apiKeyConfigured()),
                new ApiScopeStatusResponse.Configured(vectorStoreConfigured),
                adminTokenRequired(),
                tracingStatus(),
                peersStatus(),
                localServiceName(),
                protectionStatus()));
    }

    private RuntimeLlmConfig runtimeConfig() {
        if (runtimeConfigProvider == null) return null;
        try {
            return runtimeConfigProvider.getIfAvailable();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** Provider info, guarded: a broken/ambiguous bean must not 500 status. */
    private LlmProviderInfo providerInfo() {
        try {
            LlmProviderInfo info = providerInfoProvider == null
                    ? null : providerInfoProvider.getIfAvailable();
            return info == null ? LlmProviderInfo.host() : info;
        } catch (RuntimeException ex) {
            return LlmProviderInfo.host();
        }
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

    private static String deriveState(boolean vectorStoreConfigured,
                                      ApiDocumentIngestor.IngestStatus ingest) {
        if (!vectorStoreConfigured) return "unavailable";
        if (ingest.inProgress()) return "indexing";
        if (ingest.ingested() && ingest.indexedDocuments() > 0) return "ready";
        if (ingest.lastAttemptFailed()) return "failed";
        return "empty";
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
                                ? null : peer.lastFetchedAt().toString()))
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
        return new ApiScopeStatusResponse.ProtectionStatus(
                !allowRemoteAdmin && !allowRemoteAccess,
                adminTokenRequired(), allowRemoteAdmin, allowRemoteAccess);
    }

    private boolean adminTokenRequired() {
        return properties.adminToken() != null && !properties.adminToken().isBlank();
    }

    /**
     * Whether a bean of the provider's type is present. A bean that exists
     * but cannot be uniquely resolved or created still counts as configured —
     * the index state/{@code lastError} carry the failure detail, and this
     * endpoint must stay up so the UI can show it.
     */
    private static boolean beanPresent(ObjectProvider<?> provider) {
        try {
            return provider.getIfAvailable() != null;
        } catch (RuntimeException ex) {
            return true;
        }
    }
}
