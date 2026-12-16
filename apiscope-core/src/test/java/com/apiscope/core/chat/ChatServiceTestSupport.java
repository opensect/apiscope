package com.apiscope.core.chat;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.port.LlmPort;
import com.apiscope.core.port.VectorStorePort;
import com.apiscope.core.retrieval.QueryExpander;
import com.apiscope.core.retrieval.RetrievalService;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/**
 * Shared, production-shaped wiring for chat service tests.
 *
 * <p>Chat no longer reads {@code VectorStorePort.findRelevantContext}
 * directly: {@link RetrievalService} runs hybrid retrieval — BM25 keyword
 * scoring over the scanned endpoint metadata plus vector documents from
 * {@code findRelevantDocuments} (metadata + similarity score), fused and
 * reranked, dropping anything below {@code apiscope.retrieval.min-score}
 * (default 0.15). Tests therefore supply what production supplies: scanned
 * {@link ApiEndpointMetadata} for the keyword half, and documents carrying
 * the metadata ingestion writes ({@code path}, {@code httpMethod},
 * {@code controller}, {@code package}, {@code method} — see
 * {@code EndpointDocuments}) with a realistic similarity score.</p>
 */
final class ChatServiceTestSupport {

    /** Similarity of a genuinely relevant document: clears min-score easily. */
    static final double RELEVANT_SCORE = 0.92;

    /** Similarity of an unrelated document: below min-score, must be dropped. */
    static final double BELOW_THRESHOLD_SCORE = 0.01;

    private ChatServiceTestSupport() {}

    static ApiScopeProperties properties() {
        // Compatibility constructor: retrieval defaults apply
        // (candidate pool 20, min-score 0.15).
        return new ApiScopeProperties(
                true, 5, null,
                "./apiscope-vector-store.json",
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of("http://localhost:5173")), null);
    }

    /** Scanned endpoints the keyword half of hybrid retrieval indexes. */
    static List<ApiEndpointMetadata> endpoints() {
        return List.of(
                endpoint("GET", "/api/users", "listUsers", "List users",
                        List.of(), null, List.of()),
                endpoint("POST", "/api/users", "createUser", "Create user",
                        List.of(), "CreateUser",
                        List.of(new ApiEndpointMetadata.RequestBodyField(
                                "name", "String", List.of(), true, List.of("NotBlank")))),
                endpoint("DELETE", "/api/users/{id}", "deleteUser", "Delete a user account",
                        List.of("id"), null, List.of()));
    }

    private static ApiEndpointMetadata endpoint(
            String method, String path, String methodName, String description,
            List<String> pathParams, String requestBodyType,
            List<ApiEndpointMetadata.RequestBodyField> requestBodyFields) {
        return new ApiEndpointMetadata(path, method, "UserController", "com.example",
                methodName, description, pathParams, List.of(), List.of(),
                requestBodyType, requestBodyFields, "String");
    }

    /**
     * A retrieved document exactly as ingestion + the vector store produce
     * it: embedded endpoint text, identity metadata, similarity score.
     */
    static VectorStorePort.RetrievedDocument document(String method, String path, double score) {
        ApiEndpointMetadata endpoint = endpoints().stream()
                .filter(e -> e.httpMethod().equals(method) && e.path().equals(path))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "No fixture endpoint " + method + " " + path));
        return new VectorStorePort.RetrievedDocument(
                endpoint.toLlmReadableText(),
                Map.of("path", endpoint.path(),
                        "httpMethod", endpoint.httpMethod(),
                        "controller", endpoint.controllerName(),
                        "package", endpoint.controllerPackage(),
                        "method", endpoint.methodName()),
                score);
    }

    /**
     * Chat service over the real hybrid {@link RetrievalService}, with only
     * the vector store and LLM mocked. Provider stubbings are lenient
     * because this setup is shared with tests (sanitize/prompt) that never
     * query them.
     */
    static ApiScopeChatService service(VectorStorePort vectorStorePort, LlmPort llmPort) {
        ApiScopeProperties properties = properties();
        List<ApiEndpointMetadata> scanned = endpoints();
        @SuppressWarnings("unchecked")
        ObjectProvider<VectorStorePort> vectorStoreProvider = mock(ObjectProvider.class);
        lenient().when(vectorStoreProvider.getIfAvailable()).thenReturn(vectorStorePort);
        @SuppressWarnings("unchecked")
        ObjectProvider<LlmPort> llmProvider = mock(ObjectProvider.class);
        lenient().when(llmProvider.getIfAvailable()).thenReturn(llmPort);
        RetrievalService retrieval =
                new RetrievalService(() -> scanned, vectorStoreProvider, properties);
        return new ApiScopeChatService(llmProvider, properties, retrieval, new QueryExpander());
    }
}
