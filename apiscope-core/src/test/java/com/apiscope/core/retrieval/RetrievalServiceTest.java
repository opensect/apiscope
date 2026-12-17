package com.apiscope.core.retrieval;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.port.VectorStorePort;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RetrievalServiceTest {

    private ApiEndpointMetadata endpoint(String method, String path, String description,
                                         List<String> queryParams) {
        return new ApiEndpointMetadata(path, method, "UserController", "com.example",
                "handle", description, List.of(), List.of(), queryParams, null, List.of(), "String");
    }

    private final List<ApiEndpointMetadata> endpoints = List.of(
            endpoint("GET", "/api/users", "List users", List.of("email")),
            endpoint("POST", "/api/users", "Create a user account", List.of()),
            endpoint("GET", "/api/orders", "List orders for customers", List.of()),
            endpoint("DELETE", "/api/users/{id}", "Delete a user", List.of()));

    @SuppressWarnings("unchecked")
    private RetrievalService service(VectorStorePort vectorStore) {
        ApiScopeProperties properties = new ApiScopeProperties(
                true, 5, null, "./apiscope-vector-store.json",
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of()), null);
        ObjectProvider<VectorStorePort> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(vectorStore);
        return new RetrievalService(() -> endpoints, provider, properties);
    }

    private VectorStorePort fakeVectors(List<VectorStorePort.RetrievedDocument> docs) {
        return new VectorStorePort() {
            @Override
            public List<String> findRelevantContext(String question, int topK) {
                return docs.stream().map(VectorStorePort.RetrievedDocument::text).toList();
            }

            @Override
            public List<RetrievedDocument> findRelevantDocuments(String question, int topK) {
                return docs;
            }
        };
    }

    private VectorStorePort.RetrievedDocument doc(String method, String path, double score) {
        return new VectorStorePort.RetrievedDocument(
                "Endpoint : [" + method + "] " + path,
                Map.of("httpMethod", method, "path", path), score);
    }

    @Test
    void exactPathAndMethodHitOutranksVagueSemanticMatch() {
        RetrievalService service = service(fakeVectors(List.of(
                doc("GET", "/api/orders", 0.95),
                doc("DELETE", "/api/users/{id}", 0.40))));

        List<RetrievedEndpoint> result =
                service.retrieve("DELETE /api/users/{id} endpoint");

        assertThat(result).isNotEmpty();
        assertThat(result.get(0).method()).isEqualTo("DELETE");
        assertThat(result.get(0).path()).isEqualTo("/api/users/{id}");
    }

    @Test
    void keywordParamNameHitRanksFirst() {
        RetrievalService service = service(fakeVectors(List.of()));

        List<RetrievedEndpoint> result = service.retrieve("search by email parameter");

        assertThat(result).isNotEmpty();
        assertThat(result.get(0).path()).isEqualTo("/api/users");
        assertThat(result.get(0).method()).isEqualTo("GET");
    }

    @Test
    void fusionPrefersEndpointRankedByBothHalves() {
        RetrievalService service = service(fakeVectors(List.of(
                doc("POST", "/api/users", 0.90),
                doc("GET", "/api/orders", 0.85))));

        List<RetrievedEndpoint> result = service.retrieve("create user account");

        assertThat(result.get(0).method()).isEqualTo("POST");
        assertThat(result.get(0).path()).isEqualTo("/api/users");
    }

    @Test
    void belowThresholdReturnsEmpty() {
        RetrievalService service = service(fakeVectors(List.of(
                doc("GET", "/api/orders", 0.01))));

        List<RetrievedEndpoint> result =
                service.retrieve("quantum entanglement photonics");

        assertThat(result).isEmpty();
    }

    @Test
    void duplicatesOfSameEndpointCollapseToOne() {
        RetrievalService service = service(fakeVectors(List.of(
                doc("GET", "/api/users", 0.90),
                doc("GET", "/api/users", 0.80))));

        List<RetrievedEndpoint> result = service.retrieve("list users");

        assertThat(result.stream()
                .filter(e -> e.path().equals("/api/users") && e.method().equals("GET")))
                .hasSize(1);
    }

    @Test
    void queryExpanderUsesHistoryCitations() {
        QueryExpander expander = new QueryExpander();
        String expanded = expander.expand("what about its delete endpoint?", List.of(
                new com.apiscope.core.model.ChatRequest.HistoryMessage(
                        "assistant", "Use [GET] /api/users to list users.")));

        assertThat(expanded).contains("/api/users").contains("GET");
    }

    @Test
    void deletedEndpointVectorDocumentIsNotResurrected() {
        RetrievalService service = service(fakeVectors(List.of(
                doc("GET", "/api/deleted", 0.99),
                doc("GET", "/api/users", 0.80))));

        List<RetrievedEndpoint> result = service.retrieve("list users");

        assertThat(result).extracting(RetrievedEndpoint::path)
                .doesNotContain("/api/deleted")
                .contains("/api/users");
    }

    @Test
    void zeroRelevanceBoostsAloneDoNotPassMinScore() {
        // Path segments are stopwords, so keyword relevance is zero and
        // the vector similarity is zero; only metadata boosts (exact
        // path fragment) fire. Boosts alone must not pass min-score.
        var only = List.of(endpoint("GET", "/api/get", "Fetch thing", List.of()));
        ApiScopeProperties properties = new ApiScopeProperties(
                true, 5, null, "./apiscope-vector-store.json",
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of()), null);
        @SuppressWarnings("unchecked")
        ObjectProvider<VectorStorePort> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(fakeVectors(List.of(
                doc("GET", "/api/get", 0.0))));
        RetrievalService service =
                new RetrievalService(() -> only, provider, properties);

        assertThat(service.retrieve("/api/get")).isEmpty();
    }

}
