package com.apiscope.core.status;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.ingestor.ApiDocumentIngestor;
import com.apiscope.core.llm.ApiscopeEmbeddingModel;
import com.apiscope.core.llm.LlmProviderInfo;
import com.apiscope.core.port.LlmPort;
import com.apiscope.core.scanner.EndpointRepository;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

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
 *   "adminTokenRequired": false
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

    @Autowired
    public ApiScopeStatusController(EndpointRepository endpointRepository,
                                    ApiDocumentIngestor ingestor,
                                    ObjectProvider<LlmPort> llmProvider,
                                    ObjectProvider<VectorStore> vectorStoreProvider,
                                    ObjectProvider<LlmProviderInfo> providerInfoProvider,
                                    ObjectProvider<ApiscopeEmbeddingModel> embeddingModelProvider,
                                    ApiScopeProperties properties,
                                    Environment environment) {
        this.endpointRepository    = endpointRepository;
        this.ingestor              = ingestor;
        this.llmProvider           = llmProvider;
        this.vectorStoreProvider   = vectorStoreProvider;
        this.providerInfoProvider  = providerInfoProvider;
        this.embeddingModelProvider  = embeddingModelProvider;
        this.properties            = properties;
        this.environment           = environment;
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
        boolean llmConfigured = beanPresent(llmProvider);
        boolean embeddingConfigured =
                beanPresent(embeddingModelProvider) || vectorStoreConfigured;
        LlmProviderInfo info = providerInfoProvider.getIfAvailable();
        if (info == null) info = LlmProviderInfo.host();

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
                tracingStatus()));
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
                tracing.enabled(), serviceName, tracing.peers().size());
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
