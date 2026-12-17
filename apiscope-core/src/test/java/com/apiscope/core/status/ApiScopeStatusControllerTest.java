package com.apiscope.core.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Status endpoint: index-state derivation from real ingestor state. */
class ApiScopeStatusControllerTest extends ApiScopeStatusTestSupport {

    @Test
    @DisplayName("GET /status reports ready after a successful ingest")
    void status_reportsReady_afterSuccessfulIngest() {
        ApiScopeStatusResponse body = body(
                ingest(false, true, 3, null, INDEXED_AT, false),
                true, true, null, 3);

        assertThat(body.backend()).isEqualTo("ok");
        assertThat(body.endpointsScanned()).isEqualTo(3);
        assertThat(body.index().state()).isEqualTo("ready");
        assertThat(body.index().indexedDocuments()).isEqualTo(3);
        assertThat(body.index().reindexInProgress()).isFalse();
        assertThat(body.index().lastError()).isNull();
        assertThat(body.index().lastIndexedAt()).isEqualTo(INDEXED_AT.toString());
        assertThat(body.llm().configured()).isTrue();
        // No info bean: host fallback for both sides.
        assertThat(body.llm().provider()).isEqualTo("host");
        assertThat(body.llm().model()).isNull();
        assertThat(body.llm().apiKeyRequired()).isFalse();
        assertThat(body.llm().apiKeyConfigured()).isFalse();
        assertThat(body.embedding().configured()).isTrue();
        assertThat(body.embedding().provider()).isEqualTo("host");
        assertThat(body.embedding().model()).isNull();
        assertThat(body.vectorStore().configured()).isTrue();
        assertThat(body.adminTokenRequired()).isFalse();
    }

    @Test
    @DisplayName("GET /status stays ready with lastError after a later reindex fails")
    void status_staysReadyWithLastError_afterFailedReindex() {
        ApiScopeStatusResponse body = body(
                ingest(false, true, 3, EMBEDDING_ERROR, INDEXED_AT, true),
                true, true, null, 3);

        assertThat(body.index().state()).isEqualTo("ready");
        assertThat(body.index().indexedDocuments()).isEqualTo(3);
        assertThat(body.index().lastError()).isEqualTo(EMBEDDING_ERROR);
        assertThat(body.index().lastIndexedAt()).isEqualTo(INDEXED_AT.toString());
    }

    @Test
    @DisplayName("GET /status reports indexing while an ingest is running")
    void status_reportsIndexing_whileIngestRunning() {
        ApiScopeStatusResponse body = body(
                ingest(true, true, 3, null, INDEXED_AT, false),
                true, true, null, 3);

        assertThat(body.index().state()).isEqualTo("indexing");
        assertThat(body.index().reindexInProgress()).isTrue();
    }

    @Test
    @DisplayName("GET /status reports failed with lastError when ingestion failed")
    void status_reportsFailedWithLastError_whenIngestionFailed() {
        ApiScopeStatusResponse body = body(
                ingest(false, false, 0, EMBEDDING_ERROR, null, true),
                true, true, null, 3);

        assertThat(body.index().state()).isEqualTo("failed");
        assertThat(body.index().indexedDocuments()).isZero();
        assertThat(body.index().reindexInProgress()).isFalse();
        assertThat(body.index().lastError()).isEqualTo(EMBEDDING_ERROR);
        assertThat(body.index().lastIndexedAt()).isNull();
    }

    @Test
    @DisplayName("GET /status reports empty before any ingest or failure")
    void status_reportsEmpty_beforeAnyIngest() {
        ApiScopeStatusResponse body = body(
                ingest(false, false, 0, null, null, false),
                true, true, null, 0);

        assertThat(body.endpointsScanned()).isZero();
        assertThat(body.index().state()).isEqualTo("empty");
        assertThat(body.index().lastError()).isNull();
        assertThat(body.index().lastIndexedAt()).isNull();
    }

    @Test
    @DisplayName("GET /status reports empty (not failed) when no endpoints were found")
    void status_reportsEmpty_whenNoEndpointsFound() {
        ApiScopeStatusResponse body = body(
                ingest(false, false, 0, "No endpoints found to ingest", null, false),
                true, true, null, 0);

        assertThat(body.index().state()).isEqualTo("empty");
        assertThat(body.index().lastError()).isEqualTo("No endpoints found to ingest");
    }

    @Test
    @DisplayName("GET /status reports unavailable when no vector store bean exists")
    void status_reportsUnavailable_whenNoVectorStore() {
        ApiScopeStatusResponse body = body(
                ingest(false, false, 0, "No vector store configured", null, false),
                true, false, null, 3);

        assertThat(body.index().state()).isEqualTo("unavailable");
        assertThat(body.vectorStore().configured()).isFalse();
        assertThat(body.index().lastError()).isEqualTo("No vector store configured");
    }

    @Test
    @DisplayName("GET /status reports llm not configured when no LlmPort bean exists")
    void status_reportsLlmNotConfigured_whenNoLlmBean() {
        ApiScopeStatusResponse body = body(
                ingest(false, true, 3, null, INDEXED_AT, false),
                false, true, null, 3);

        assertThat(body.llm().configured()).isFalse();
        assertThat(body.index().state()).isEqualTo("ready");
    }

    @Test
    @DisplayName("GET /status reports adminTokenRequired when a token is configured")
    void status_reportsAdminTokenRequired_whenTokenConfigured() {
        ApiScopeStatusResponse body = body(
                ingest(false, true, 3, null, INDEXED_AT, false),
                true, true, "test-token", 3);

        assertThat(body.adminTokenRequired()).isTrue();
    }

    @Test
    @DisplayName("GET /status reports no admin token required when token is unset")
    void status_reportsAdminTokenNotRequired_whenTokenUnset() {
        ApiScopeStatusResponse body = body(
                ingest(false, true, 3, null, INDEXED_AT, false),
                true, true, null, 3);

        assertThat(body.adminTokenRequired()).isFalse();
    }

    @Test
    @DisplayName("GET /status reports no admin token required when token is blank")
    void status_reportsAdminTokenNotRequired_whenTokenBlank() {
        ApiScopeStatusResponse body = body(
                ingest(false, true, 3, null, INDEXED_AT, false),
                true, true, "   ", 3);

        assertThat(body.adminTokenRequired()).isFalse();
    }


    @Test
    void status_survivesBrokenProviderInfoBean() {
        providerInfoThrows = true;

        var response = body(ingest(false, true, 3, null, INDEXED_AT, false),
                true, true, null, 3);

        assertThat(response.llm().provider()).isEqualTo("host");
    }

}
