package com.apiscope.core.aiservice;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.model.ChatRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ConnectException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AiResilienceTest {

    @Test
    void circuitBreakerOpensAndHalfOpenProbeCloses() {
        MutableClock clock = new MutableClock();
        var settings = new ApiScopeProperties.AiService.Resilience(
                true, 2, 30, 0, 0, 0, 4, 1);
        var breaker = new AiCircuitBreaker(settings, clock);
        assertThat(breaker.tryAcquire()).isTrue();
        breaker.onTransportFailure(AiCircuitBreaker.Permit.NORMAL);
        breaker.onTransportFailure(AiCircuitBreaker.Permit.NORMAL);
        assertThat(breaker.state()).isEqualTo(AiCircuitBreaker.State.OPEN);
        assertThat(breaker.tryAcquire()).isFalse();
        clock.advance(Duration.ofSeconds(31));
        assertThat(breaker.state())
                .isEqualTo(AiCircuitBreaker.State.HALF_OPEN);
        assertThat(breaker.tryAcquire()).isTrue();
        assertThat(breaker.tryAcquire()).isFalse();
        breaker.onReachable(AiCircuitBreaker.Permit.PROBE);
        assertThat(breaker.state()).isEqualTo(AiCircuitBreaker.State.CLOSED);
    }

    @Test
    void idempotentGetRetriesButChatDoesNot() {
        AtomicInteger calls = new AtomicInteger();
        AiServiceTransport flaky = new AiServiceTransport() {
            @Override public Response send(Request request)
                    throws IOException {
                if (calls.incrementAndGet() < 3) {
                    throw new ConnectException("down");
                }
                return new Response(200,
                        "{\"state\":\"ready\",\"documentCount\":1}");
            }
            @Override public java.util.concurrent.CompletableFuture<StreamResponse>
                    sendStream(Request request) {
                throw new UnsupportedOperationException();
            }
        };
        var client = new AiServiceClient(settings(2), new ObjectMapper(),
                flaky);
        // Idempotent GETs retry transport failures...
        assertThat(client.config().status()).isEqualTo(200);
        assertThat(calls).hasValue(3);
        assertThat(client.metricsSnapshot())
                .containsEntry("retries", 2L);

        // ...but the status/index GET is a single attempt: polling
        // must not multiply load on a struggling service.
        AtomicInteger statusCalls = new AtomicInteger();
        AiServiceTransport downForStatus = new AiServiceTransport() {
            @Override public Response send(Request request)
                    throws IOException {
                statusCalls.incrementAndGet();
                throw new ConnectException("down");
            }
            @Override public java.util.concurrent.CompletableFuture<StreamResponse>
                    sendStream(Request request) {
                throw new UnsupportedOperationException();
            }
        };
        var statusClient = new AiServiceClient(settings(2),
                new ObjectMapper(), downForStatus);
        assertThat(statusClient.indexSnapshot().reachable()).isFalse();
        assertThat(statusCalls).hasValue(1);

        AtomicInteger chatCalls = new AtomicInteger();
        AiServiceTransport down = new AiServiceTransport() {
            @Override public Response send(Request request)
                    throws IOException {
                chatCalls.incrementAndGet();
                throw new ConnectException("down");
            }
            @Override public java.util.concurrent.CompletableFuture<StreamResponse>
                    sendStream(Request request) {
                throw new UnsupportedOperationException();
            }
        };
        var chatClient = new AiServiceClient(settings(2),
                new ObjectMapper(), down);
        assertThatThrownBy(() -> chatClient.chat(new ChatRequest("hi")))
                .isInstanceOf(AiServiceException.class);
        assertThat(chatCalls).hasValue(1);
    }

    @Test
    void correlationIdHeaderIsSent() {
        StubAiService stub = new StubAiService();
        stub.handler = request -> StubAiService.Response.json(200, "{}");
        stub.client().config();
        assertThat(stub.requests.get(0).header("X-Correlation-ID"))
                .isNotBlank();
    }

    private static ApiScopeProperties.AiService settings(int retries) {
        var resilience = new ApiScopeProperties.AiService.Resilience(
                false, 5, 30, retries, 0, 0, 4, 1);
        return new ApiScopeProperties.AiService(true,
                ApiScopeProperties.AiService.Mode.EXTERNAL,
                "http://127.0.0.1:8765", null,
                ApiScopeProperties.AiService.Embedded.defaults(), resilience,
                2, 10, 10, 2, 0, 1, 2, 0);
    }

    private static final class MutableClock extends Clock {
        private Instant instant = Instant.parse("2026-12-18T00:00:00Z");
        void advance(Duration duration) { instant = instant.plus(duration); }
        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return instant; }
    }
}
