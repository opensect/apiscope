package com.apiscope.core.status;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.ingestor.ApiDocumentIngestor;
import com.apiscope.core.llm.ApiscopeEmbeddingModel;
import com.apiscope.core.llm.LlmProviderInfo;
import com.apiscope.core.peers.AggregatedEndpointRepository;
import com.apiscope.core.peers.PeerAggregationStatus;
import com.apiscope.core.port.LlmPort;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.StandardEnvironment;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Status peers contract: shape, aggregated count, and no URL/token leak. */
class ApiScopePeerStatusTest {

    private ApiEndpointMetadata endpoint(String service, String path) {
        return new ApiEndpointMetadata(path, "GET", "UserController",
                "com.example", "handle", "List users",
                List.of(), List.of(), List.of(), null, List.of(), "UserResponse",
                false, false, service, List.of(), List.of(), List.of(), List.of());
    }

    @SuppressWarnings("unchecked")
    private ApiScopeStatusController controller(
            AggregatedEndpointRepository aggregated,
            ApiScopeProperties properties,
            List<ApiEndpointMetadata> endpoints) {
        ApiDocumentIngestor ingestor = mock(ApiDocumentIngestor.class);
        when(ingestor.ingestStatus()).thenReturn(
                new ApiDocumentIngestor.IngestStatus(
                        false, true, endpoints.size(), null,
                        Instant.parse("2026-12-16T06:00:00Z"), false));
        ObjectProvider<LlmPort> llm = mock(ObjectProvider.class);
        ObjectProvider<VectorStore> vectors = mock(ObjectProvider.class);
        when(vectors.getIfAvailable()).thenReturn(mock(VectorStore.class));
        ObjectProvider<LlmProviderInfo> info = mock(ObjectProvider.class);
        ObjectProvider<ApiscopeEmbeddingModel> embedding = mock(ObjectProvider.class);
        ObjectProvider<AggregatedEndpointRepository> aggregatedProvider =
                mock(ObjectProvider.class);
        when(aggregatedProvider.getIfAvailable()).thenReturn(aggregated);
        return new ApiScopeStatusController(() -> endpoints, ingestor, llm,
                vectors, info, embedding, properties,
                new StandardEnvironment(), aggregatedProvider);
    }

    private ApiScopeProperties properties(List<String> peers, String token,
                                          List<String> tracingPeers) {
        return new ApiScopeProperties(
                true, 5, null, "./store.json",
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of()), null,
                ApiScopeProperties.Llm.none(),
                ApiScopeProperties.Retrieval.defaults(),
                new ApiScopeProperties.Tracing(true, null, tracingPeers,
                        null, 1.0, 10000, 2),
                peers, token, ApiScopeProperties.Index.defaults(),
                ApiScopeProperties.Security.defaults());
    }

    @Test
    void peersShapeAggregatedCountAndNoLeaks() throws Exception {
        AggregatedEndpointRepository aggregated =
                mock(AggregatedEndpointRepository.class);
        when(aggregated.peerStatus()).thenReturn(new PeerAggregationStatus(
                true, 2, List.of(
                        new PeerAggregationStatus.PeerInfo("billing", "reachable", 2,
                                Instant.parse("2026-12-16T06:00:00Z")),
                        new PeerAggregationStatus.PeerInfo("peer-2", "stale", 0, null))));
        when(aggregated.localServiceName()).thenReturn("payments");
        var endpoints = List.of(endpoint("payments", "/api/users"),
                endpoint("billing", "/api/users"),
                endpoint("billing", "/api/invoices"));
        var properties = properties(
                List.of("billing=http://billing.internal:8080",
                        "http://users.internal:8080"),
                "peer-secret-value", List.of());

        ApiScopeStatusResponse body =
                controller(aggregated, properties, endpoints).status().getBody();
        String jsonText = new ObjectMapper().writeValueAsString(body);
        JsonNode json = new ObjectMapper().readTree(jsonText);

        assertThat(body.endpointsScanned()).isEqualTo(3);
        assertThat(body.localServiceName()).isEqualTo("payments");
        assertThat(json.get("peers").get("configured").asBoolean()).isTrue();
        assertThat(json.get("peers").get("totalEndpoints").asInt()).isEqualTo(2);
        assertThat(json.get("peers").get("peers").get(0).get("label").asText())
                .isEqualTo("billing");
        assertThat(json.get("peers").get("peers").get(0).get("state").asText())
                .isEqualTo("reachable");
        assertThat(json.get("peers").get("peers").get(1).get("label").asText())
                .isEqualTo("peer-2");
        assertThat(json.get("peers").get("peers").get(1).get("state").asText())
                .isEqualTo("stale");
        assertThat(json.get("peers").get("peers").get(1)
                .get("lastFetchedAt").isNull()).isTrue();
        assertThat(json.get("tracing").get("peerCount").asInt()).isEqualTo(2);
        assertThat(jsonText)
                .doesNotContain("billing.internal")
                .doesNotContain("users.internal")
                .doesNotContain("peer-secret-value")
                .doesNotContain("http://");
    }

    @Test
    void tracingPeerCountFallsBackToTracingPeers() {
        var properties = properties(List.of(), null,
                List.of("legacy=http://legacy.internal:8080"));

        ApiScopeStatusResponse body = controller(null, properties,
                List.of(endpoint("payments", "/api/users"))).status().getBody();

        assertThat(body.tracing().peerCount()).isEqualTo(1);
        // No aggregated repository: configured peer shows as pending.
        assertThat(body.peers().configured()).isTrue();
        assertThat(body.peers().peers().get(0).label()).isEqualTo("legacy");
        assertThat(body.peers().peers().get(0).state()).isEqualTo("pending");
    }

    @Test
    void noPeersReportsUnconfigured() {
        var properties = properties(List.of(), null, List.of());

        ApiScopeStatusResponse body = controller(null, properties,
                List.of(endpoint("payments", "/api/users"))).status().getBody();

        assertThat(body.peers().configured()).isFalse();
        assertThat(body.peers().totalEndpoints()).isZero();
        assertThat(body.peers().peers()).isEmpty();
        assertThat(body.tracing().peerCount()).isZero();
        assertThat(body.localServiceName()).isEqualTo("local");
    }
}
