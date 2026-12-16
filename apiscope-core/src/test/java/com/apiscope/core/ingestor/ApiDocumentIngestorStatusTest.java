package com.apiscope.core.ingestor;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/** Ingestion status recording for the status endpoint. */
class ApiDocumentIngestorStatusTest extends ApiDocumentIngestorTestSupport {

    @Test
    @DisplayName("ingestStatus() reports ingested state after a successful ingest")
    void ingestStatus_afterSuccessfulIngest_reportsIngested() {
        ingestor.onScanCompleted(eventWith(List.of(userEndpoint())));

        var status = ingestor.ingestStatus();
        assertThat(status.inProgress()).isFalse();
        assertThat(status.ingested()).isTrue();
        assertThat(status.indexedDocuments()).isEqualTo(1);
        assertThat(status.lastError()).isNull();
        assertThat(status.lastIndexedAt()).isNotNull();
        assertThat(status.lastAttemptFailed()).isFalse();
    }

    @Test
    @DisplayName("ingestStatus() records a plain-English summary, never the raw exception message")
    void ingestStatus_afterEmbeddingFailure_recordsSummaryWithoutRawMessage() {
        doThrow(new RuntimeException(
                "connect to http://internal-host:11434 failed, store at /home/someone/store.json"))
                .when(vectorStore).add(any());

        ingestor.onScanCompleted(eventWith(List.of(userEndpoint())));

        var status = ingestor.ingestStatus();
        assertThat(status.ingested()).isFalse();
        assertThat(status.indexedDocuments()).isZero();
        assertThat(status.lastAttemptFailed()).isTrue();
        assertThat(status.lastError()).contains("Embedding failed");
        assertThat(status.lastError()).doesNotContain("internal-host");
        assertThat(status.lastError()).doesNotContain("/home/");
        assertThat(status.lastIndexedAt()).isNull();
    }

    @Test
    @DisplayName("ingestStatus() keeps the previous index and records the error after a failed reindex")
    void ingestStatus_afterFailedReindex_keepsPreviousIndexAndRecordsError() {
        ingestor.onScanCompleted(eventWith(List.of(userEndpoint())));
        doThrow(new RuntimeException("Embedding model not available"))
                .when(vectorStore).add(any());

        assertThatThrownBy(() -> ingestor.reindex(List.of(userEndpoint())))
                .isInstanceOf(ApiDocumentIngestor.IngestionException.class);

        var status = ingestor.ingestStatus();
        assertThat(status.ingested()).isTrue();
        assertThat(status.indexedDocuments()).isEqualTo(1);
        assertThat(status.lastAttemptFailed()).isTrue();
        assertThat(status.lastError()).contains("Embedding failed");
        assertThat(status.lastIndexedAt()).isNotNull();
    }

    @Test
    @DisplayName("ingestStatus() records no-endpoints as an outcome, not a failure")
    void ingestStatus_whenNoEndpoints_recordsOutcomeNotFailure() {
        ingestor.onScanCompleted(eventWith(List.of()));

        var status = ingestor.ingestStatus();
        assertThat(status.ingested()).isFalse();
        assertThat(status.indexedDocuments()).isZero();
        assertThat(status.lastAttemptFailed()).isFalse();
        assertThat(status.lastError()).isEqualTo("No endpoints found to ingest");
    }

    @Test
    @DisplayName("ingestStatus() records no-vector-store as an outcome, not a failure")
    void ingestStatus_withoutVectorStore_recordsOutcomeNotFailure() {
        @SuppressWarnings("unchecked")
        ObjectProvider<VectorStore> noStoreProvider = mock(ObjectProvider.class);
        when(noStoreProvider.getIfAvailable()).thenReturn(null);
        var noStoreIngestor = new ApiDocumentIngestor(noStoreProvider, properties());

        noStoreIngestor.onScanCompleted(eventWith(List.of(userEndpoint())));

        var status = noStoreIngestor.ingestStatus();
        assertThat(status.ingested()).isFalse();
        assertThat(status.indexedDocuments()).isZero();
        assertThat(status.lastAttemptFailed()).isFalse();
        assertThat(status.lastError()).isEqualTo("No vector store configured");
    }
}