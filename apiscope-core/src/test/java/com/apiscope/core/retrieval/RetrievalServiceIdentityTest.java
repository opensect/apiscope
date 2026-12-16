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

/** Same method+path in two services must stay two retrieval candidates. */
class RetrievalServiceIdentityTest {

    private ApiEndpointMetadata users(String service, String description) {
        return new ApiEndpointMetadata("/api/users", "GET", "UserController",
                "com.example", "handleUsers", description,
                List.of(), List.of(), List.of("email"), null, List.of(),
                "UserResponse", false, false, service,
                List.of(), List.of(), List.of(), List.of());
    }

    private final List<ApiEndpointMetadata> endpoints = List.of(
            users("payments", "List payment users by email"),
            users("billing", "List billing users by email"));

    @SuppressWarnings("unchecked")
    private RetrievalService service(List<VectorStorePort.RetrievedDocument> docs) {
        return service(docs, endpoints);
    }

    @SuppressWarnings("unchecked")
    private RetrievalService service(List<VectorStorePort.RetrievedDocument> docs,
                                     List<ApiEndpointMetadata> scanned) {
        ApiScopeProperties properties = new ApiScopeProperties(
                true, 5, null, "./apiscope-vector-store.json",
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of()), null);
        ObjectProvider<VectorStorePort> provider = mock(ObjectProvider.class);
        VectorStorePort vectorStore = new VectorStorePort() {
            @Override
            public List<String> findRelevantContext(String question, int topK) {
                return docs.stream().map(RetrievedDocument::text).toList();
            }

            @Override
            public List<RetrievedDocument> findRelevantDocuments(
                    String question, int topK) {
                return docs;
            }
        };
        when(provider.getIfAvailable()).thenReturn(vectorStore);
        return new RetrievalService(() -> scanned, provider, properties);
    }

    @Test
    void keywordRetrievalKeepsBothServicesWithSources() {
        List<RetrievedEndpoint> result =
                service(List.of()).retrieve("list users by email");

        assertThat(result).extracting(RetrievedEndpoint::serviceName)
                .containsExactlyInAnyOrder("payments", "billing");
        assertThat(result.stream().map(e -> e.source().serviceName()).toList())
                .containsExactlyInAnyOrder("payments", "billing");
    }

    @Test
    void vectorMetadataServiceNameDistinguishesCandidates() {
        var billingDoc = new VectorStorePort.RetrievedDocument(
                users("billing", "List billing users by email").toLlmReadableText(),
                Map.of("httpMethod", "GET", "path", "/api/users",
                        "serviceName", "billing"), 0.95);
        var paymentsDoc = new VectorStorePort.RetrievedDocument(
                users("payments", "List payment users by email").toLlmReadableText(),
                Map.of("httpMethod", "GET", "path", "/api/users",
                        "serviceName", "payments"), 0.90);

        List<RetrievedEndpoint> result = service(List.of(billingDoc, paymentsDoc))
                .retrieve("list users by email");

        assertThat(result).extracting(RetrievedEndpoint::serviceName)
                .containsExactlyInAnyOrder("payments", "billing");
    }

    @Test
    void vectorTextServiceLineIsTheFallbackIdentity() {
        // No metadata at all: identity comes from Endpoint/Service lines.
        var billingDoc = new VectorStorePort.RetrievedDocument(
                users("billing", "List billing users by email").toLlmReadableText(),
                Map.of(), 0.95);

        // No scanned endpoints: only the document text can identify it.
        List<RetrievedEndpoint> result = service(List.of(billingDoc), List.of())
                .retrieve("list users by email");

        assertThat(result).extracting(RetrievedEndpoint::serviceName)
                .containsExactly("billing");
        assertThat(result.stream()
                .filter(e -> e.serviceName().equals("billing"))
                .findFirst().orElseThrow().text())
                .contains("billing users");
    }

    @Test
    void duplicateDocumentsForOneServiceCollapse() {
        var doc = new VectorStorePort.RetrievedDocument(
                users("billing", "List billing users by email").toLlmReadableText(),
                Map.of("httpMethod", "GET", "path", "/api/users",
                        "serviceName", "billing"), 0.95);

        List<RetrievedEndpoint> result =
                service(List.of(doc, doc)).retrieve("list users by email");

        assertThat(result.stream()
                .filter(e -> e.serviceName().equals("billing"))).hasSize(1);
    }
}
