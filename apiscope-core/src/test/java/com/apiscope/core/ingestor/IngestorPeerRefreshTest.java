package com.apiscope.core.ingestor;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.document.Document;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** Peer aggregation hooks in the ingestor: refresh ingest + startup skip. */
class IngestorPeerRefreshTest extends ApiDocumentIngestorTestSupport {

    private ApiScopeProperties peerProperties() {
        return new ApiScopeProperties(
                true, 5, null, tempDir.resolve("peer-store.json").toString(),
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of()), null,
                ApiScopeProperties.Llm.none(),
                ApiScopeProperties.Retrieval.defaults(),
                ApiScopeProperties.Tracing.defaults(),
                List.of("billing=http://billing.internal:8080"), null,
                ApiScopeProperties.Index.defaults(),
                ApiScopeProperties.Security.defaults());
    }

    private ApiEndpointMetadata billingEndpoint() {
        return new ApiEndpointMetadata("/api/users", "GET", "UserController",
                "com.example", "handleUsers", "List users",
                List.of(), List.of(), List.of(), null, List.of(), "UserResponse",
                false, false, "billing", List.of(), List.of(), List.of(), List.of());
    }

    @Test
    void startupScanSkipsLocalOnlyIngestWhenPeersConfigured() {
        ApiDocumentIngestor peerIngestor =
                new ApiDocumentIngestor(vectorStoreProvider, peerProperties());

        peerIngestor.onScanCompleted(eventWith(List.of(userEndpoint())));

        verify(vectorStore, never()).add(anyList());
    }

    @Test
    void refreshIngestWorksWhenLocalEmptyButPeersPresent() {
        ingestor.refreshIngest(List.of(billingEndpoint()));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Document>> captor =
                ArgumentCaptor.forClass(List.class);
        verify(vectorStore).add(captor.capture());
        assertThat(captor.getValue()).hasSize(1);
        assertThat(captor.getValue().get(0).getMetadata())
                .containsEntry("serviceName", "billing");
        assertThat(ingestor.ingestStatus().indexedDocuments()).isEqualTo(1);
    }

    @Test
    void refreshIngestEmptyClearsStaleDocuments() {
        ingestor.refreshIngest(List.of(billingEndpoint()));

        ingestor.refreshIngest(List.of());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<String>> deleted =
                ArgumentCaptor.forClass(List.class);
        verify(vectorStore).delete(deleted.capture());
        assertThat(deleted.getValue()).hasSize(1);
        assertThat(ingestor.ingestStatus().indexedDocuments()).isZero();
        assertThat(ingestor.ingestStatus().lastAttemptFailed()).isFalse();
    }

    @Test
    void forcedReindexEmptyStillRefuses() {
        assertThatThrownBy(() -> ingestor.reindex(List.of()))
                .isInstanceOf(ApiDocumentIngestor.IngestionException.class)
                .hasMessageContaining("refusing to replace");
        verify(vectorStore, never()).delete(anyList());
    }
}
