package com.apiscope.core.ingestor;

import com.apiscope.core.config.EmbeddingIdentity;
import com.apiscope.core.config.VectorStoreMarker;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.document.Document;
import org.springframework.beans.factory.ObjectProvider;

import java.nio.file.Files;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/**
 * Ingestion lifecycle gaps: stale-document cleanup, marker-verified skip,
 * marker mismatch re-embed, and forced-reindex refusals.
 */
class IngestorStaleAndMarkerTest extends ApiDocumentIngestorTestSupport {

    private static ApiEndpointMetadata endpoint(String path, String method) {
        return new ApiEndpointMetadata(path, method, "C", "handle", "desc",
                List.of(), List.of(), List.of(), null, null);
    }

    @Test
    @DisplayName("reindex with a changed endpoint set deletes stale documents")
    void reindex_deletesStaleDocuments() {
        ingestor.onScanCompleted(eventWith(List.of(
                endpoint("/api/users", "GET"), endpoint("/api/old", "GET"))));
        ingestor.reindex(List.of(endpoint("/api/users", "GET")));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<String>> deleted = ArgumentCaptor.forClass(List.class);
        verify(vectorStore).delete(deleted.capture());
        assertThat(deleted.getValue()).hasSize(1);
        // The deleted id is the stale endpoint's deterministic document id,
        // not the surviving endpoint's.
        String survivingId = EndpointDocuments
                .toDocuments(List.of(endpoint("/api/users", "GET"))).get(0).getId();
        assertThat(deleted.getValue()).doesNotContain(survivingId);
        assertThat(ingestor.ingestStatus().indexedDocuments()).isEqualTo(1);
    }

    @Test
    @DisplayName("marker matching the current endpoints skips re-embedding on startup")
    void markerMatch_skipsIngest() throws Exception {
        List<ApiEndpointMetadata> endpoints = List.of(endpoint("/api/users", "GET"));
        List<Document> documents = EndpointDocuments.toDocuments(endpoints);
        VectorStoreMarker.write(properties().vectorStorePath(),
                EndpointDocuments.fingerprint(documents),
                EmbeddingIdentity.of(properties()),
                java.util.Set.of(documents.get(0).getId()));

        // Fresh ingestor (simulated restart) over the same store path.
        ApiDocumentIngestor restarted =
                new ApiDocumentIngestor(vectorStoreProvider, properties());
        restarted.onScanCompleted(eventWith(endpoints));

        verify(vectorStore, never()).add(any());
        assertThat(restarted.ingestStatus().ingested()).isTrue();
        assertThat(restarted.ingestStatus().indexedDocuments()).isEqualTo(1);
        assertThat(restarted.ingestStatus().lastIndexedAt()).isNull();
    }

    @Test
    @DisplayName("marker for different endpoints does not skip: re-embeds and cleans stale")
    void markerMismatch_reembeds() throws Exception {
        List<ApiEndpointMetadata> oldEndpoints = List.of(endpoint("/api/old", "GET"));
        List<Document> oldDocuments = EndpointDocuments.toDocuments(oldEndpoints);
        VectorStoreMarker.write(properties().vectorStorePath(),
                EndpointDocuments.fingerprint(oldDocuments),
                java.util.Set.of(oldDocuments.get(0).getId()));

        ApiDocumentIngestor restarted =
                new ApiDocumentIngestor(vectorStoreProvider, properties());
        restarted.onScanCompleted(eventWith(List.of(endpoint("/api/users", "GET"))));

        verify(vectorStore, times(1)).add(any());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<String>> deleted = ArgumentCaptor.forClass(List.class);
        verify(vectorStore).delete(deleted.capture());
        assertThat(deleted.getValue()).containsExactly(oldDocuments.get(0).getId());
    }

    @Test
    @DisplayName("corrupt marker file is ignored and ingestion proceeds")
    void corruptMarker_ignored() throws Exception {
        String storePath = properties().vectorStorePath();
        Files.writeString(java.nio.file.Path.of(storePath + ".meta"), "{not json!!");

        ingestor.onScanCompleted(eventWith(List.of(endpoint("/api/users", "GET"))));

        verify(vectorStore, times(1)).add(any());
        assertThat(ingestor.ingestStatus().ingested()).isTrue();
    }

    @Test
    @DisplayName("forced reindex with zero endpoints refuses to empty the index")
    void forcedReindex_emptyEndpointsRefused() {
        ingestor.onScanCompleted(eventWith(List.of(endpoint("/api/users", "GET"))));

        assertThatThrownBy(() -> ingestor.reindex(List.of()))
                .isInstanceOf(ApiDocumentIngestor.IngestionException.class)
                .hasMessageContaining("refusing to replace");
        verify(vectorStore, never()).delete(anyList());
    }

    @Test
    @DisplayName("forced reindex without a vector store throws instead of silently passing")
    void forcedReindex_noVectorStoreThrows() {
        @SuppressWarnings("unchecked")
        ObjectProvider<org.springframework.ai.vectorstore.VectorStore> empty =
                mock(ObjectProvider.class);
        when(empty.getIfAvailable()).thenReturn(null);
        ApiDocumentIngestor noStore = new ApiDocumentIngestor(empty, properties());

        assertThatThrownBy(() -> noStore.reindex(List.of(endpoint("/api/users", "GET"))))
                .isInstanceOf(ApiDocumentIngestor.IngestionException.class)
                .hasMessageContaining("No VectorStore available");
    }

    @Test
    @DisplayName("near-duplicate endpoints collapse to one indexed document")
    void duplicateEndpoints_collapse() {
        ApiEndpointMetadata first = endpoint("/api/users", "GET");
        ApiEndpointMetadata duplicate = endpoint("/api/users", "GET");

        ingestor.onScanCompleted(eventWith(List.of(first, duplicate)));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Document>> captor = ArgumentCaptor.forClass(List.class);
        verify(vectorStore).add(captor.capture());
        assertThat(captor.getValue()).hasSize(1);
        assertThat(ingestor.ingestStatus().indexedDocuments()).isEqualTo(1);
    }

    @Test
    @DisplayName("old marker without embedding identity re-ingests once")
    void oldMarkerWithoutIdentity_reingests() throws Exception {
        List<ApiEndpointMetadata> endpoints = List.of(endpoint("/api/users", "GET"));
        List<Document> documents = EndpointDocuments.toDocuments(endpoints);
        // Pre-identity marker format.
        VectorStoreMarker.write(properties().vectorStorePath(),
                EndpointDocuments.fingerprint(documents),
                java.util.Set.of(documents.get(0).getId()));

        ApiDocumentIngestor restarted =
                new ApiDocumentIngestor(vectorStoreProvider, properties());
        restarted.onScanCompleted(eventWith(endpoints));

        verify(vectorStore, times(1)).add(any());
        // And the rewritten marker now carries the identity.
        assertThat(VectorStoreMarker.read(properties().vectorStorePath())
                .orElseThrow().embeddingIdentity()).isNotNull();
    }

    @Test
    @DisplayName("marker write failure removes the stale marker")
    void markerWriteFailure_deletesStaleMarker() throws Exception {
        // A directory where the marker file belongs makes the write fail.
        java.nio.file.Path markerDir =
                java.nio.file.Path.of(properties().vectorStorePath() + ".meta");
        Files.createDirectories(markerDir);

        ingestor.onScanCompleted(eventWith(
                List.of(endpoint("/api/users", "GET"))));

        assertThat(ingestor.ingestStatus().ingested()).isTrue();
        assertThat(Files.exists(markerDir)).isFalse();
    }

}
