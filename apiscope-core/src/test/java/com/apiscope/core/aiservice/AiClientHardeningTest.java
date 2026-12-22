package com.apiscope.core.aiservice;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.model.ChatRequest;
import com.apiscope.core.model.ChatStreamEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Audit hardening for the AI client: half-open probe settlement,
 * streaming cancellation, and response-size caps.
 */
class AiClientHardeningTest {

    @Test
    void abandonedProbeReleasesHalfOpenSlot() {
        MutableClock clock = new MutableClock();
        var settings = new ApiScopeProperties.AiService.Resilience(
                true, 1, 30, 0, 0, 0, 4, 0);
        var breaker = new AiCircuitBreaker(settings, clock);
        breaker.onTransportFailure(AiCircuitBreaker.Permit.NORMAL);
        clock.advance(Duration.ofSeconds(31));

        var probe = breaker.tryAcquirePermit();
        assertThat(probe).isEqualTo(AiCircuitBreaker.Permit.PROBE);
        assertThat(breaker.tryAcquirePermit()).isNull();
        // A normal permit must not clear someone else's probe...
        breaker.onAbandoned(AiCircuitBreaker.Permit.NORMAL);
        assertThat(breaker.tryAcquirePermit()).isNull();
        // ...but abandoning the probe itself frees the slot.
        breaker.onAbandoned(probe);
        assertThat(breaker.tryAcquirePermit())
                .isEqualTo(AiCircuitBreaker.Permit.PROBE);
    }

    @Test
    void staleNormalCallDoesNotSettleHalfOpenProbe() {
        MutableClock clock = new MutableClock();
        var settings = new ApiScopeProperties.AiService.Resilience(
                true, 1, 30, 0, 0, 0, 4, 0);
        var breaker = new AiCircuitBreaker(settings, clock);
        breaker.onTransportFailure(AiCircuitBreaker.Permit.NORMAL);
        clock.advance(Duration.ofSeconds(31));

        var probe = breaker.tryAcquirePermit();
        assertThat(probe).isEqualTo(AiCircuitBreaker.Permit.PROBE);
        // A stale NORMAL call admitted before the breaker opened
        // answers while the probe is in flight: neither its success
        // nor its failure may settle the probe or close/re-open the
        // breaker over it.
        breaker.onReachable(AiCircuitBreaker.Permit.NORMAL);
        assertThat(breaker.state())
                .isEqualTo(AiCircuitBreaker.State.HALF_OPEN);
        assertThat(breaker.tryAcquirePermit()).isNull();
        breaker.onTransportFailure(AiCircuitBreaker.Permit.NORMAL);
        assertThat(breaker.state())
                .isEqualTo(AiCircuitBreaker.State.HALF_OPEN);
        assertThat(breaker.tryAcquirePermit()).isNull();
        // The probe's own result decides.
        breaker.onReachable(probe);
        assertThat(breaker.state())
                .isEqualTo(AiCircuitBreaker.State.CLOSED);
        assertThat(breaker.tryAcquirePermit())
                .isEqualTo(AiCircuitBreaker.Permit.NORMAL);
    }

    @Test
    void runtimeTransportFailureDoesNotLeakProbe() {
        AtomicInteger calls = new AtomicInteger();
        AiServiceTransport transport = new AiServiceTransport() {
            @Override public Response send(Request request)
                    throws IOException {
                int call = calls.incrementAndGet();
                if (call == 1) throw new ConnectException("down");
                if (call == 2) throw new IllegalStateException("bug");
                return new Response(200, "{}");
            }
            @Override public CompletableFuture<StreamResponse> sendStream(
                    Request request) {
                throw new UnsupportedOperationException();
            }
        };
        var resilience = new ApiScopeProperties.AiService.Resilience(
                true, 1, 1, 0, 0, 0, 4, 0);
        var client = new AiServiceClient(settings(resilience),
                new ObjectMapper(), transport);

        assertThatThrownBy(client::config)
                .isInstanceOf(AiServiceException.class);
        // Breaker open (threshold 1); after the open interval the
        // probe hits a runtime transport failure...
        sleep(1100);
        assertThatThrownBy(client::config)
                .isInstanceOf(AiServiceException.class);
        // ...and the next probe is admitted instead of wedging.
        sleep(1100);
        assertThat(client.config().status()).isEqualTo(200);
    }

    @Test
    void streamCancelClosesLinesAndReleasesBulkhead() throws Exception {
        AtomicBoolean linesClosed = new AtomicBoolean();
        CountDownLatch firstEvent = new CountDownLatch(1);
        AiServiceTransport transport = new AiServiceTransport() {
            @Override public Response send(Request request) {
                return new Response(200, "{}");
            }
            @Override public CompletableFuture<StreamResponse> sendStream(
                    Request request) {
                Stream<String> lines = Stream.of(
                                "event: token", "data: hello", "")
                        .onClose(() -> linesClosed.set(true));
                // Concatenate a blocking tail: the stream stays open
                // until closed/cancelled.
                Stream<String> blocking = Stream.generate(() -> {
                    while (!linesClosed.get()) {
                        try {
                            Thread.sleep(25);
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                    throw new IllegalStateException("stream closed");
                });
                // Close action models closing the socket: it
                // unblocks the pending read without Stream.close()
                // during consumption (which deadlocks).
                return CompletableFuture.supplyAsync(() ->
                        new StreamResponse(200,
                                Stream.concat(lines, blocking),
                                () -> linesClosed.set(true)));
            }
        };
        var resilience = new ApiScopeProperties.AiService.Resilience(
                false, 5, 30, 0, 0, 0, 1, 0);
        var client = new AiServiceClient(settings(resilience),
                new ObjectMapper(), transport);
        AtomicBoolean completed = new AtomicBoolean();
        AtomicBoolean errored = new AtomicBoolean();
        Runnable cancel = client.chatStream(new ChatRequest("hi"),
                new AiServiceClient.StreamListener() {
                    @Override public void onEvent(ChatStreamEvent event) {
                        firstEvent.countDown();
                    }
                    @Override public void onError(AiServiceException ex) {
                        errored.set(true);
                    }
                    @Override public void onComplete() {
                        completed.set(true);
                    }
                });
        assertThat(firstEvent.await(5, TimeUnit.SECONDS)).isTrue();
        cancel.run();
        assertThat(linesClosed).isTrue();
        // Bulkhead permit released: a normal call goes through even
        // though the stream never finished on its own.
        assertThat(client.config().status()).isEqualTo(200);
        Thread.sleep(200);
        assertThat(completed).isFalse();
        assertThat(errored).isFalse();
    }

    @Test
    void transportCapsStreamLineAndTotalBytes() {
        // One 100 KB line is bounded, not allocated whole.
        byte[] bigLine = ("data: " + "y".repeat(100_000) + "\n\n")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try (Stream<String> lines = JdkAiServiceTransport.boundedLines(
                new java.io.ByteArrayInputStream(bigLine), () -> {},
                1024, 1_000_000)) {
            List<String> read = lines.toList();
            assertThat(read).hasSize(2); // data line + blank line
            assertThat(read.get(0).length())
                    .isLessThanOrEqualTo(1024 + 20);
        }
        // Total stream cap: reading past it fails the stream with the
        // too-large marker the client maps to a plain 502.
        try (Stream<String> lines = JdkAiServiceTransport.boundedLines(
                new java.io.ByteArrayInputStream(bigLine), () -> {},
                1024, 4096)) {
            assertThatThrownBy(lines::toList)
                    .isInstanceOf(java.io.UncheckedIOException.class)
                    .cause().isInstanceOf(JdkAiServiceTransport
                            .ResponseTooLargeException.class);
        }
    }

    @Test
    void externalBaseUrlValidationRejectsUserinfoQueryFragment() {
        assertThat(AiServiceBaseUrl.parse("http://127.0.0.1:8765"))
                .isNotNull();
        assertThat(AiServiceBaseUrl.parse("https://ai.example/prefix"))
                .isNotNull();
        assertThat(AiServiceBaseUrl.parse(
                "http://user:pass@127.0.0.1:8765")).isNull();
        assertThat(AiServiceBaseUrl.parse(
                "http://127.0.0.1:8765?x=1")).isNull();
        assertThat(AiServiceBaseUrl.parse(
                "http://127.0.0.1:8765#frag")).isNull();
        assertThat(AiServiceBaseUrl.parse("ftp://127.0.0.1")).isNull();
        assertThat(AiServiceBaseUrl.parse("http://127.0.0.1:99999"))
                .isNull();
        assertThat(AiServiceBaseUrl.isLoopback(
                URI.create("http://localhost:8765"))).isTrue();
        assertThat(AiServiceBaseUrl.isLoopback(
                URI.create("http://ai.example:8765"))).isFalse();
    }

    @Test
    void indexSnapshotIsSingleFlightAndKeyedToEndpoint() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        AiServiceTransport transport = new AiServiceTransport() {
            @Override public Response send(Request request) {
                calls.incrementAndGet();
                sleep(300);
                return new Response(200,
                        "{\"state\":\"ready\",\"documentCount\":1}");
            }
            @Override public CompletableFuture<StreamResponse> sendStream(
                    Request request) {
                throw new UnsupportedOperationException();
            }
        };
        var endpoint = new java.util.concurrent.atomic
                .AtomicReference<>(new AiServiceEndpointProvider.Snapshot(
                        true,
                        ApiScopeProperties.AiService.Mode.EXTERNAL,
                        AiServiceEndpointProvider.State.EXTERNAL,
                        URI.create("http://127.0.0.1:8765"), null, null));
        AiServiceEndpointProvider provider = endpoint::get;
        var resilience = new ApiScopeProperties.AiService.Resilience(
                false, 5, 30, 0, 0, 0, 32, 0);
        var settings = new ApiScopeProperties.AiService(true,
                ApiScopeProperties.AiService.Mode.EXTERNAL,
                "http://127.0.0.1:8765", null,
                ApiScopeProperties.AiService.Embedded.defaults(),
                resilience, 2, 10, 10, 2, 60, 1, 2, 0);
        var client = new AiServiceClient(settings, new ObjectMapper(),
                transport, provider);

        var threads = new java.util.ArrayList<Thread>();
        for (int i = 0; i < 8; i++) {
            Thread thread = new Thread(client::indexSnapshot);
            threads.add(thread);
            thread.start();
        }
        for (Thread thread : threads) thread.join(10_000);
        assertThat(calls).hasValue(1);

        // A restarted child on a new port is not served stale status.
        endpoint.set(new AiServiceEndpointProvider.Snapshot(true,
                ApiScopeProperties.AiService.Mode.EXTERNAL,
                AiServiceEndpointProvider.State.EXTERNAL,
                URI.create("http://127.0.0.1:9999"), null, null));
        client.indexSnapshot();
        assertThat(calls).hasValue(2);
    }

    @Test
    void indexSnapshotWaiterServesStaleInsteadOfBlocking()
            throws Exception {
        AtomicInteger calls = new AtomicInteger();
        var fetchStarted = new CountDownLatch(1);
        var releaseFetch = new CountDownLatch(1);
        AiServiceTransport transport = new AiServiceTransport() {
            @Override public Response send(Request request) {
                if (calls.incrementAndGet() > 1) {
                    fetchStarted.countDown();
                    try {
                        releaseFetch.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }
                return new Response(200,
                        "{\"state\":\"ready\",\"documentCount\":1}");
            }
            @Override public CompletableFuture<StreamResponse> sendStream(
                    Request request) {
                throw new UnsupportedOperationException();
            }
        };
        var resilience = new ApiScopeProperties.AiService.Resilience(
                false, 5, 30, 0, 0, 0, 32, 0);
        // statusCacheSeconds=0: cache is never fresh, so every call
        // would fetch — the waiter must still not block.
        var client = new AiServiceClient(settings(resilience),
                new ObjectMapper(), transport);
        assertThat(client.indexSnapshot().reachable()).isTrue();

        Thread fetcher = new Thread(client::indexSnapshot);
        fetcher.start();
        assertThat(fetchStarted.await(10, TimeUnit.SECONDS)).isTrue();
        long started = System.nanoTime();
        var stale = client.indexSnapshot();
        long elapsedMs = java.util.concurrent.TimeUnit.NANOSECONDS
                .toMillis(System.nanoTime() - started);
        assertThat(stale.reachable()).isTrue();
        assertThat(elapsedMs).isLessThan(5_000);
        releaseFetch.countDown();
        fetcher.join(10_000);
        assertThat(calls).hasValue(2);
    }

    @Test
    void syncDocumentsPreChecksCaps() {
        var resilience = new ApiScopeProperties.AiService.Resilience(
                false, 5, 30, 0, 0, 0, 32, 0);
        var settings = new ApiScopeProperties.AiService(true,
                ApiScopeProperties.AiService.Mode.EXTERNAL,
                "http://127.0.0.1:8765", null,
                ApiScopeProperties.AiService.Embedded.defaults(),
                resilience, 2, 10, 10, 2, 0, 1, 2, 0,
                4096, 16384, 1, 10);
        AiServiceTransport transport = new AiServiceTransport() {
            @Override public Response send(Request request) {
                return new Response(202, "{}");
            }
            @Override public CompletableFuture<StreamResponse> sendStream(
                    Request request) {
                throw new UnsupportedOperationException();
            }
        };
        var client = new AiServiceClient(settings, new ObjectMapper(),
                transport);
        var doc = new EndpointDocuments.Document("id",
                "x".repeat(50), Map.of());
        assertThatThrownBy(() -> client.syncDocuments(
                List.of(doc, doc), "fp"))
                .isInstanceOf(AiServiceException.class)
                .satisfies(ex -> assertThat(
                        ((AiServiceException) ex).status())
                        .isEqualTo(400));
        assertThatThrownBy(() -> client.syncDocuments(
                List.of(doc), "fp"))
                .isInstanceOf(AiServiceException.class)
                .hasMessageContaining("sync-max-document-text-chars");
    }

    @Test
    void validationErrorsCarryKind() {
        var controller = new AiServiceProxyController(
                org.mockito.Mockito.mock(AiServiceClient.class));
        var response = controller.models("x".repeat(51));
        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody().toString())
                .contains("kind=validation");
    }

    private static ApiScopeProperties.AiService settings(
            ApiScopeProperties.AiService.Resilience resilience) {
        return new ApiScopeProperties.AiService(true,
                ApiScopeProperties.AiService.Mode.EXTERNAL,
                "http://127.0.0.1:8765", null,
                ApiScopeProperties.AiService.Embedded.defaults(),
                resilience, 2, 10, 10, 2, 0, 1, 2, 0);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }

    private static final class MutableClock extends Clock {
        private Instant instant = Instant.parse("2026-12-18T00:00:00Z");
        void advance(Duration duration) { instant = instant.plus(duration); }
        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return instant; }
    }
}
