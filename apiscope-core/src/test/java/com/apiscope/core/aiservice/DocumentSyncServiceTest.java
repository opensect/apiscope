package com.apiscope.core.aiservice;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Document sync: async push, retry with backoff, recovery without a
 * Java restart, unchanged-set skipping, and manual reindex semantics.
 * Stub AI service only — no real Python process.
 */
class DocumentSyncServiceTest {

    private StubAiService stub;
    private DocumentSyncService sync;

    @BeforeEach
    void startStub() throws Exception {
        stub = new StubAiService();
    }

    @AfterEach
    void stopStub() {
        if (sync != null) sync.shutdown();
        stub.close();
    }

    private DocumentSyncService newSync() {
        var properties = stub.properties();
        sync = new DocumentSyncService(stub.client(properties), properties);
        return sync;
    }

    private static List<ApiEndpointMetadata> endpoints() {
        return List.of(new ApiEndpointMetadata("/api/users", "GET",
                "UserController", "com.example", "users", "List users",
                List.of(), List.of(), List.of(), null, List.of(),
                "UserResponse", false, false, "payments",
                List.of(), List.of(), List.of(), List.of(), List.of()));
    }

    private void awaitSyncRequests(int count) throws Exception {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            if (stub.requestsTo("/documents/sync").size() >= count
                    && !sync.syncPending()) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("expected " + count + " sync request(s), got "
                + stub.requestsTo("/documents/sync").size()
                + ", pending=" + sync.syncPending());
    }

    @Test
    @DisplayName("sync pushes documents asynchronously and clears pending")
    void sync_success() throws Exception {
        stub.handler = request -> StubAiService.Response.json(202, "{}");
        newSync().syncAsync(endpoints());

        awaitSyncRequests(1);
        assertThat(stub.requestsTo("/documents/sync")).hasSize(1);
        assertThat(sync.syncPending()).isFalse();
    }

    @Test
    @DisplayName("unchanged document set is not re-sent")
    void sync_unchangedSkipped() throws Exception {
        stub.handler = request -> StubAiService.Response.json(202, "{}");
        var service = newSync();
        service.syncAsync(endpoints());
        awaitSyncRequests(1);

        service.syncAsync(endpoints());
        Thread.sleep(300);
        assertThat(stub.requestsTo("/documents/sync")).hasSize(1);
    }

    @Test
    @DisplayName("down service: sync retries with backoff and recovers alone")
    void sync_retryThenRecovery() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        stub.handler = request -> calls.incrementAndGet() < 3
                ? StubAiService.Response.json(503,
                        "{\"error\":\"starting\",\"kind\":\"ai-service-unavailable\"}")
                : StubAiService.Response.json(202, "{}");
        newSync().syncAsync(endpoints());

        // Initial delay 1s, then 2s backoff: recovery needs no restart
        // and no new trigger from the caller.
        awaitSyncRequests(3);
        assertThat(calls.get()).isEqualTo(3);
        assertThat(sync.syncPending()).isFalse();
    }

    @Test
    @DisplayName("disabled: nothing is synced")
    void sync_disabled() throws Exception {
        var properties = stub.properties(false, null);
        sync = new DocumentSyncService(stub.client(properties), properties);
        sync.syncAsync(endpoints());
        Thread.sleep(300);
        assertThat(stub.requests).isEmpty();
        assertThat(sync.syncPending()).isFalse();
    }

    @Test
    @DisplayName("manual reindex is one forced sync (no double embedding)")
    void reindex_success() {
        stub.handler = request -> StubAiService.Response.json(202, "{}");
        newSync().reindex(endpoints());

        assertThat(stub.requests).extracting(StubAiService.Request::path)
                .containsExactly("/internal/v1/documents/sync");
        assertThat(stub.requests.get(0).body()).contains("\"force\":true");
    }

    @Test
    @DisplayName("AI service restarted empty: reconciliation re-syncs alone")
    void reconcile_resyncsAfterEmptyRestart() throws Exception {
        // Sync accepted, but the index then reports empty (fresh
        // service): the periodic check (2s in stub properties) must
        // re-send the last set without any new caller trigger.
        stub.handler = request -> request.path().endsWith("/index")
                ? StubAiService.Response.json(200,
                        "{\"state\":\"empty\",\"documentCount\":0,"
                                + "\"retainedDocumentCount\":0}")
                : StubAiService.Response.json(202, "{}");
        newSync().syncAsync(endpoints());
        awaitSyncRequests(1);

        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline
                && stub.requestsTo("/documents/sync").size() < 2) {
            Thread.sleep(50);
        }
        assertThat(stub.requestsTo("/documents/sync").size())
                .isGreaterThanOrEqualTo(2);
    }

    @Test
    @DisplayName("manual reindex refuses an empty endpoint set")
    void reindex_emptyRefused() {
        assertThatThrownBy(() -> newSync().reindex(List.of()))
                .isInstanceOf(AiServiceException.class)
                .satisfies(ex -> {
                    var error = (AiServiceException) ex;
                    assertThat(error.status()).isEqualTo(409);
                    assertThat(error.kind()).isEqualTo("no-endpoints");
                });
        assertThat(stub.requests).isEmpty();
    }

    @Test
    @DisplayName("manual reindex with the service down answers 503")
    void reindex_serviceDown() {
        var down = StubAiService.down();
        var properties = down.properties();
        sync = new DocumentSyncService(down.client(properties), properties);

        assertThatThrownBy(() -> sync.reindex(endpoints()))
                .isInstanceOf(AiServiceException.class)
                .extracting(ex -> ((AiServiceException) ex).kind())
                .isEqualTo("ai-service-unavailable");
    }

    @Test
    @DisplayName("retry delay doubles up to the configured cap")
    void retryDelay_backoff() {
        var settings = new ApiScopeProperties.AiService(true,
                "http://127.0.0.1:8765", null, 2, 120, 300, 2, 5, 5, 60, 0);
        assertThat(DocumentSyncService.retryDelaySeconds(1, settings))
                .isEqualTo(5);
        assertThat(DocumentSyncService.retryDelaySeconds(2, settings))
                .isEqualTo(10);
        assertThat(DocumentSyncService.retryDelaySeconds(3, settings))
                .isEqualTo(20);
        assertThat(DocumentSyncService.retryDelaySeconds(10, settings))
                .isEqualTo(60);
    }
}
