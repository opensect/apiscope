package com.apiscope.core.status;

import com.apiscope.core.config.ApiScopeProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.apiscope.core.ingestor.ApiDocumentIngestor;
import com.apiscope.core.ingestor.ApiDocumentIngestor.IngestStatus;
import com.apiscope.core.llm.ApiscopeEmbeddingModel;
import com.apiscope.core.llm.LlmProviderInfo;
import com.apiscope.core.port.LlmPort;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.apiscope.core.scanner.EndpointRepository;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Shared mock wiring for status endpoint tests. Subclasses split by concern:
 * index-state derivation vs provider reporting / JSON contract.
 */
@ExtendWith(MockitoExtension.class)
abstract class ApiScopeStatusTestSupport {

    protected static final Instant INDEXED_AT = Instant.parse("2026-12-16T05:37:04Z");
    protected static final String EMBEDDING_ERROR =
            "Embedding failed — is the embedding model reachable? (ConnectException)";

    @Mock
    private EndpointRepository endpointRepository;

    @Mock
    private ApiDocumentIngestor ingestor;

    @Mock
    private ObjectProvider<LlmPort> llmProvider;

    @Mock
    private ObjectProvider<VectorStore> vectorStoreProvider;

    @Mock
    private LlmPort llmPort;

    @Mock
    private VectorStore vectorStore;

    @Mock
    private ObjectProvider<LlmProviderInfo> providerInfoProvider;

    @Mock
    private ObjectProvider<ApiscopeEmbeddingModel> embeddingModelProvider;

    // ApiscopeEmbeddingModel is a record (final, unmockable by design) and
    // the status controller only checks the bean's presence, so use a real
    // holder wrapping a mocked EmbeddingModel interface.
    private final ApiscopeEmbeddingModel embeddingModel =
            new ApiscopeEmbeddingModel(mock(EmbeddingModel.class));

    /** Info bean the controller sees; null exercises the host fallback. */
    protected LlmProviderInfo infoToReturn;

    /** When true, the provider-info provider throws (ambiguous bean). */
    protected boolean providerInfoThrows;

    /** Whether APIScope's own embedding model bean exists. */
    protected boolean embeddingModelPresent;

    private ApiScopeStatusController controller(IngestStatus ingest,
                                                boolean llmConfigured,
                                                boolean vectorStoreConfigured,
                                                String adminToken,
                                                int endpointsScanned) {
        when(endpointRepository.getScannedEndpoints()).thenReturn(endpoints(endpointsScanned));
        when(ingestor.ingestStatus()).thenReturn(ingest);
        when(llmProvider.getIfAvailable()).thenReturn(llmConfigured ? llmPort : null);
        when(vectorStoreProvider.getIfAvailable())
                .thenReturn(vectorStoreConfigured ? vectorStore : null);
        if (providerInfoThrows) {
            when(providerInfoProvider.getIfAvailable())
                    .thenThrow(new IllegalStateException("ambiguous"));
        } else {
            when(providerInfoProvider.getIfAvailable()).thenReturn(infoToReturn);
        }
        when(embeddingModelProvider.getIfAvailable())
                .thenReturn(embeddingModelPresent ? embeddingModel : null);
        return new ApiScopeStatusController(endpointRepository, ingestor, llmProvider,
                vectorStoreProvider, providerInfoProvider, embeddingModelProvider,
                properties(adminToken));
    }

    protected ApiScopeStatusResponse body(IngestStatus ingest,
                                boolean llmConfigured,
                                boolean vectorStoreConfigured,
                                String adminToken,
                                int endpointsScanned) {
        ResponseEntity<ApiScopeStatusResponse> response =
                controller(ingest, llmConfigured, vectorStoreConfigured, adminToken,
                        endpointsScanned).status();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return Objects.requireNonNull(response.getBody());
    }

    protected static IngestStatus ingest(boolean inProgress, boolean ingested, int indexedDocuments,
                                       String lastError, Instant lastIndexedAt,
                                       boolean lastAttemptFailed) {
        return new IngestStatus(inProgress, ingested, indexedDocuments,
                lastError, lastIndexedAt, lastAttemptFailed);
    }

    private static List<ApiEndpointMetadata> endpoints(int count) {
        return IntStream.range(0, count)
                .mapToObj(i -> new ApiEndpointMetadata(
                        "/api/items/" + i, "GET", "ItemController", "getItem" + i,
                        "Get item " + i, List.of(), List.of(), List.of(), null, null))
                .toList();
    }

    private static ApiScopeProperties properties(String adminToken) {
        return new ApiScopeProperties(
                true, 5, null,
                "./apiscope-vector-store.json",
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of("http://localhost:5173")),
                adminToken
        );
    }

    protected static Set<String> fieldNames(JsonNode node) {
        Set<String> names = new TreeSet<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }
}
