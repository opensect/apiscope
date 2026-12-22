package com.apiscope.core.aiservice;

import com.apiscope.core.scanner.ApiEndpointMetadata;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Audit hardening for document sync: empty sets never wipe the index
 * in the background, non-retryable 4xx answers stop retrying, and a
 * manual reindex cannot be overwritten by a stale queued sync.
 */
class DocumentSyncHardeningTest {

    private StubAiService stub;
    private DocumentSyncService sync;

    @BeforeEach
    void startStub() {
        stub = new StubAiService();
        var properties = stub.properties();
        sync = new DocumentSyncService(stub.client(properties), properties);
    }

    @AfterEach
    void stopStub() {
        sync.shutdown();
        stub.close();
    }

    @Test
    void emptyBackgroundSyncNeverWipesIndex() throws Exception {
        stub.handler = request -> StubAiService.Response.json(202, "{}");
        sync.syncAsync(List.of());
        sync.syncAsync(null);
        Thread.sleep(400);
        assertThat(stub.requestsTo("/documents/sync")).isEmpty();
        assertThat(sync.syncPending()).isFalse();

        // The explicit clear path does sync the empty set.
        sync.clearDocuments();
        awaitSyncRequests(1);
        assertThat(stub.requestsTo("/documents/sync").get(0).body())
                .contains("\"documents\":[]");
    }

    @Test
    void nonRetryable4xxStopsRetrying() throws Exception {
        stub.handler = request -> StubAiService.Response.json(400,
                "{\"error\":\"bad documents\",\"kind\":\"validation\"}");
        sync.syncAsync(endpoints("/api/users"));
        awaitSyncRequests(1);
        Thread.sleep(1500);
        assertThat(stub.requestsTo("/documents/sync")).hasSize(1);
        assertThat(sync.syncPending()).isFalse();
    }

    @Test
    void rateLimited429StillRetries() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        stub.handler = request -> calls.incrementAndGet() < 2
                ? StubAiService.Response.json(429,
                        "{\"error\":\"slow down\",\"kind\":\"rate-limited\"}")
                : StubAiService.Response.json(202, "{}");
        sync.syncAsync(endpoints("/api/users"));
        awaitSyncRequests(2);
        assertThat(sync.syncPending()).isFalse();
    }

    @Test
    void reindexSupersedesQueuedBackgroundSync() throws Exception {
        CountDownLatch firstSyncStarted = new CountDownLatch(1);
        CountDownLatch releaseFirstSync = new CountDownLatch(1);
        AtomicInteger syncCalls = new AtomicInteger();
        stub.handler = request -> {
            if (request.path().endsWith("/documents/sync")
                    && syncCalls.incrementAndGet() == 1) {
                firstSyncStarted.countDown();
                try {
                    releaseFirstSync.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
            return StubAiService.Response.json(202, "{}");
        };
        // Background sync A goes in flight and blocks.
        sync.syncAsync(endpoints("/api/old"));
        assertThat(firstSyncStarted.await(5, TimeUnit.SECONDS)).isTrue();
        // Background sync B queues behind it.
        sync.syncAsync(endpoints("/api/stale"));
        // Manual reindex C must land after A, and stale B must never
        // be written after C.
        Thread reindex = new Thread(
                () -> sync.reindex(endpoints("/api/new")));
        reindex.start();
        Thread.sleep(300);
        releaseFirstSync.countDown();
        reindex.join(10_000);
        Thread.sleep(500);

        List<String> bodies = stub.requestsTo("/documents/sync").stream()
                .map(StubAiService.Request::body)
                .toList();
        assertThat(bodies).hasSize(2);
        assertThat(bodies.get(0)).contains("/api/old");
        assertThat(bodies.get(1)).contains("/api/new");
        assertThat(sync.syncPending()).isFalse();
    }

    @Test
    void documentIdsDistinguishOverloadedHandlers() {
        var first = endpoint("/api/users", List.of("id"));
        var second = endpoint("/api/users", List.of("name"));
        assertThat(EndpointDocuments.documentId(first))
                .isNotEqualTo(EndpointDocuments.documentId(second));
        assertThat(EndpointDocuments.toDocuments(List.of(first, second)))
                .hasSize(2);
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

    private static List<ApiEndpointMetadata> endpoints(String path) {
        return List.of(endpoint(path, List.of()));
    }

    private static ApiEndpointMetadata endpoint(String path,
                                                List<String> queryParams) {
        return new ApiEndpointMetadata(path, "GET",
                "UserController", "com.example", "users", "List users",
                List.of(), queryParams, List.of(), null, List.of(),
                "UserResponse", false, false, "payments",
                List.of(), List.of(), List.of(), List.of(), List.of());
    }
}
