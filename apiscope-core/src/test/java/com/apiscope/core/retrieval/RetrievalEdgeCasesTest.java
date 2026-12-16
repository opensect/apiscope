package com.apiscope.core.retrieval;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.model.ChatRequest;
import com.apiscope.core.port.VectorStorePort;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Retrieval edge cases not covered by RetrievalServiceTest: empty index,
 * vector-store failure, identity parsing, duplicate relevance, limits,
 * method-signal penalty, and the keyword/fusion/expansion units.
 */
class RetrievalEdgeCasesTest {

    private static ApiEndpointMetadata endpoint(String method, String path, String description) {
        return new ApiEndpointMetadata(path, method, "UserController", "com.example",
                "handle", description, List.of(), List.of(), List.of(), null,
                List.of(), "String");
    }

    private static ApiScopeProperties properties(int topK, int pool, double minScore) {
        return new ApiScopeProperties(true, topK, null, "./store.json",
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of()), null,
                ApiScopeProperties.Llm.none(),
                new ApiScopeProperties.Retrieval(pool, minScore));
    }

    @SuppressWarnings("unchecked")
    private static RetrievalService service(List<ApiEndpointMetadata> endpoints,
                                            VectorStorePort vectorStore,
                                            ApiScopeProperties properties) {
        ObjectProvider<VectorStorePort> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(vectorStore);
        return new RetrievalService(() -> endpoints, provider, properties);
    }

    private static VectorStorePort vectors(List<VectorStorePort.RetrievedDocument> docs) {
        return new VectorStorePort() {
            @Override public List<String> findRelevantContext(String q, int k) {
                return docs.stream().map(VectorStorePort.RetrievedDocument::text).toList();
            }
            @Override public List<RetrievedDocument> findRelevantDocuments(String q, int k) {
                return docs;
            }
        };
    }

    private static VectorStorePort.RetrievedDocument doc(String method, String path, Double score) {
        return new VectorStorePort.RetrievedDocument(
                "Endpoint : [" + method + "] " + path,
                Map.of("httpMethod", method, "path", path), score);
    }

    @Test
    @DisplayName("empty index and no vector store retrieves nothing, never throws")
    void emptyIndex_returnsEmpty() {
        RetrievalService service = service(List.of(), null, properties(5, 20, 0.15));
        assertThat(service.retrieve("list users")).isEmpty();
        assertThat(service.retrieve(null)).isEmpty();
        assertThat(service.retrieve("")).isEmpty();
    }

    @Test
    @DisplayName("vector store failure degrades to keyword-only retrieval")
    void vectorFailure_keywordOnlyStillWorks() {
        VectorStorePort broken = new VectorStorePort() {
            @Override public List<String> findRelevantContext(String q, int k) {
                throw new IllegalStateException("store down");
            }
            @Override public List<RetrievedDocument> findRelevantDocuments(String q, int k) {
                throw new IllegalStateException("store down");
            }
        };
        RetrievalService service = service(
                List.of(endpoint("GET", "/api/users", "List users")),
                broken, properties(5, 20, 0.15));

        List<RetrievedEndpoint> result = service.retrieve("list users");

        assertThat(result).hasSize(1);
        assertThat(result.get(0).path()).isEqualTo("/api/users");
    }

    @Test
    @DisplayName("vector document without metadata identity is parsed from its text")
    void vectorDocIdentityFromText() {
        var noMetadata = new VectorStorePort.RetrievedDocument(
                "Endpoint : [POST] /api/payments\nCreates a payment", Map.of(), 0.9);
        RetrievalService service = service(List.of(), vectors(List.of(noMetadata)),
                properties(5, 20, 0.15));

        List<RetrievedEndpoint> result = service.retrieve("make a payment");

        assertThat(result).hasSize(1);
        assertThat(result.get(0).method()).isEqualTo("POST");
        assertThat(result.get(0).path()).isEqualTo("/api/payments");
    }

    @Test
    @DisplayName("vector document with no identity anywhere is skipped, not crashed on")
    void vectorDocWithoutIdentity_skipped() {
        var anonymous = new VectorStorePort.RetrievedDocument(
                "some unrelated text", Map.of(), 0.99);
        RetrievalService service = service(List.of(), vectors(List.of(anonymous)),
                properties(5, 20, 0.15));

        assertThat(service.retrieve("anything")).isEmpty();
    }

    @Test
    @DisplayName("duplicate vector documents keep the strongest relevance score")
    void duplicateVectorDocs_keepStrongestScore() {
        List<ApiEndpointMetadata> endpoints =
                List.of(endpoint("GET", "/api/users", "List users"));
        RetrievalService strongFirst = service(endpoints, vectors(List.of(
                doc("GET", "/api/users", 0.95), doc("GET", "/api/users", 0.05))),
                properties(5, 20, 0.15));
        RetrievalService weakOnly = service(endpoints, vectors(List.of(
                doc("GET", "/api/users", 0.05))), properties(5, 20, 0.15));

        double withDuplicate = strongFirst.retrieve("users").get(0).score();
        double weakScore = weakOnly.retrieve("users").get(0).score();

        assertThat(withDuplicate).isGreaterThan(weakScore);
    }

    @Test
    @DisplayName("null vector score uses the documented unknown relevance, still retrievable")
    void nullVectorScore_stillRetrievable() {
        RetrievalService service = service(List.of(),
                vectors(List.of(doc("GET", "/api/users", null))),
                properties(5, 20, 0.15));

        assertThat(service.retrieve("users")).hasSize(1);
    }

    @Test
    @DisplayName("top-k caps the result even when more candidates pass the threshold")
    void topK_capsResults() {
        List<ApiEndpointMetadata> endpoints = IntStream.range(0, 8)
                .mapToObj(i -> endpoint("GET", "/api/users/" + i, "List users " + i))
                .toList();
        RetrievalService service = service(endpoints, null, properties(3, 20, 0.01));

        assertThat(service.retrieve("list users")).hasSize(3);
    }

    @Test
    @DisplayName("method mismatch is penalised, not hard-filtered away")
    void methodMismatch_penalisedNotFiltered() {
        List<ApiEndpointMetadata> endpoints =
                List.of(endpoint("GET", "/api/users", "List users"));
        RetrievalService service = service(endpoints,
                vectors(List.of(doc("GET", "/api/users", 0.40))),
                properties(5, 20, 0.15));

        // Question asks DELETE but only the GET endpoint exists: it must
        // still surface (boost/penalty semantics), just scored lower than
        // the same question with the matching method.
        List<RetrievedEndpoint> mismatched = service.retrieve("DELETE users");
        List<RetrievedEndpoint> matched = service.retrieve("GET users");

        assertThat(mismatched).hasSize(1);
        assertThat(mismatched.get(0).score()).isLessThan(matched.get(0).score());
    }

    @Test
    @DisplayName("rank fusion normalises first-in-every-list to 1.0 and breaks ties by rank sum")
    void rankFusion_normalisationAndTies() {
        Map<String, Double> fused = RankFusion.fuse(List.of(
                List.of("a", "b"), List.of("b", "a"), List.of("a")));

        assertThat(fused.get("a")).isGreaterThan(fused.get("b"));
        assertThat(RankFusion.fuse(List.of(List.of("x"), List.of("x"))).get("x"))
                .isEqualTo(1.0);
        assertThat(RankFusion.fuse(List.of())).isEmpty();
    }

    @Test
    @DisplayName("keyword tokenizer splits camelCase, stems plurals, drops stopwords")
    void keywordTokenizer_rules() {
        assertThat(KeywordScorer.tokenize("getUserAccounts emailAddress"))
                .containsExactly("user", "account", "email", "address");
        assertThat(KeywordScorer.tokenize("the list of all APIs")).isEmpty();
        assertThat(KeywordScorer.tokenize(null)).isEmpty();
        assertThat(KeywordScorer.tokenize("categories")).containsExactly("category");
        assertThat(KeywordScorer.tokenize("status")).containsExactly("status");
    }

    @Test
    @DisplayName("query expansion uses only the last six turns and tolerates null content")
    void queryExpander_recentTurnsOnly() {
        QueryExpander expander = new QueryExpander();
        List<ChatRequest.HistoryMessage> history = new java.util.ArrayList<>();
        history.add(new ChatRequest.HistoryMessage("assistant", "Use [GET] /api/old"));
        for (int i = 0; i < 5; i++) {
            history.add(new ChatRequest.HistoryMessage("user", "filler " + i));
        }
        history.add(new ChatRequest.HistoryMessage("assistant", null));
        history.add(new ChatRequest.HistoryMessage("assistant", "Use [POST] /api/new"));

        String expanded = expander.expand("and its body?", history);

        assertThat(expanded).contains("/api/new").doesNotContain("/api/old");
        assertThat(expander.expand("plain", List.of())).isEqualTo("plain");
        assertThat(expander.expand("plain", null)).isEqualTo("plain");
    }

    @Test
    @DisplayName("signal extractor: lowercase method word needs endpoint context")
    void signalExtractor_methodWords() {
        QuerySignalExtractor extractor = new QuerySignalExtractor();
        List<ApiEndpointMetadata> endpoints =
                List.of(endpoint("GET", "/api/users", "List users"));

        assertThat(extractor.extract("how do I get users", endpoints).method()).isNull();
        assertThat(extractor.extract("the delete endpoint for users", endpoints).method())
                .isEqualTo("DELETE");
        assertThat(extractor.extract("UserController list", endpoints).controllerNames())
                .containsExactly("UserController");
        assertThat(extractor.extract(null, endpoints).method()).isNull();
    }
}
