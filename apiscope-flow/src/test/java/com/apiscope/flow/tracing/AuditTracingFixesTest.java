package com.apiscope.flow.tracing;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.web.reactive.function.client.ClientResponse;
import reactor.core.Disposable;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AuditTracingFixesTest {

    private TracingService service(double ratio, SpanStore store) {
        return new TracingService(new TracingProperties(
                true, "svc", List.of(), null, ratio, 10000, 2), store, null);
    }

    @Test
    void inboundSampledFlagCannotForceRecording() {
        TracingService service = service(0.01, new SpanStore(1000));
        String unsampledTrace = null;
        for (int i = 1; i < 10_000 && unsampledTrace == null; i++) {
            // Sampling hashes the first 16 hex chars, so vary those.
            String candidate = String.format("%016x%016x", i, i);
            if (!service.isSampled(candidate)) unsampledTrace = candidate;
        }
        assertThat(unsampledTrace).isNotNull();
        String header = TraceParent.format(
                unsampledTrace, TraceParent.newSpanId(), true);
        assertThat(service.startServerContext(header, null, null).sampled())
                .isFalse();
        // At ratio 1.0 the inbound flag is honoured.
        TracingService all = service(1.0, new SpanStore(1000));
        String traceId = TraceParent.newTraceId();
        assertThat(all.startServerContext(TraceParent.format(
                traceId, TraceParent.newSpanId(), true), null, null).sampled())
                .isTrue();
    }

    @Test
    void inFlightTraceCannotBeJoinedTwiceConcurrently() {
        TracingService service = service(0.0, new SpanStore(1000));
        String traceId = TraceParent.newTraceId();
        String header = TraceParent.format(
                traceId, TraceParent.newSpanId(), true);
        TraceContext first = service.startServerContext(header, null, null);
        assertThat(first.traceId()).isEqualTo(traceId);
        // Second concurrent claim on the same unknown-parent trace forks.
        assertThat(service.startServerContext(header, null, null).traceId())
                .isNotEqualTo(traceId);
        // After the first server span completes, the slot is released
        // (ratio 0: no span recorded, so the trace is joinable again).
        service.recordServerSpan(first, "GET", "/x", 200, null, 1, 2);
        assertThat(service.startServerContext(header, null, null).traceId())
                .isEqualTo(traceId);
    }

    @Test
    void tracestateValidatedAndCapped() {
        assertThat(TraceParent.validateTracestate("vendor=value"))
                .isEqualTo("vendor=value");
        assertThat(TraceParent.validateTracestate("not a tracestate!!"))
                .isNull();
        assertThat(TraceParent.validateTracestate("a=1,a=2")).isNull();
        assertThat(TraceParent.validateTracestate("a=" + "x".repeat(600)))
                .isNull();
        TraceContext context = new TraceContext(
                TraceParent.newTraceId(), TraceParent.newSpanId(), null,
                true, "bad state with spaces and = signs ==");
        assertThat(context.tracestate()).isNull();
    }

    @Test
    void unsampledDbSpansSkippedAndInternalCapApplied() {
        SpanStore store = new SpanStore(100_000);
        TracingService service = service(1.0, store);
        String traceId = TraceParent.newTraceId();
        TraceContext unsampled = new TraceContext(
                traceId, TraceParent.newSpanId(), null, false, null);
        service.recordDbSpans(unsampled,
                List.of("select * from users where id = 1"), 1, 2);
        assertThat(store.size()).isZero();

        TraceContext sampled = new TraceContext(
                traceId, TraceParent.newSpanId(), null, true, null);
        for (int i = 0; i < SpanStore.MAX_INTERNAL_PER_TRACE + 100; i++) {
            service.recordInternalSpan(sampled.child(TraceParent.newSpanId()),
                    "Svc.m" + i, null, 1, 2);
        }
        service.recordServerSpan(sampled, "GET", "/x", 200, null, 1, 2);
        assertThat(store.traceSpanCount(traceId))
                .isEqualTo(SpanStore.MAX_INTERNAL_PER_TRACE + 1);
    }

    @Test
    void peerParsingCapsSpansAttributesAndDropsNulls() throws Exception {
        StringBuilder json = new StringBuilder("{\"spans\":[");
        for (int i = 0; i < PeerCollector.MAX_SPANS_PER_PEER + 50; i++) {
            if (i > 0) json.append(',');
            json.append("{\"traceId\":\"").append("a".repeat(32))
                    .append("\",\"spanId\":\"").append(String.format("%016x", i + 1))
                    .append("\",\"serviceName\":\"svc\",\"operationName\":\"op\"")
                    .append(",\"kind\":\"server\",\"startEpochMs\":1,\"endEpochMs\":2")
                    .append(",\"durationMs\":1,\"status\":\"ok\",\"attributes\":{");
            for (int a = 0; a < 40; a++) {
                if (a > 0) json.append(',');
                json.append("\"k").append(a).append("\":\"")
                        .append("v".repeat(600)).append('"');
            }
            json.append(",\"nothing\":null}}");
        }
        json.append("]}");
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        List<Span> spans = PeerCollector.parseSpans(mapper, json.toString());
        assertThat(spans).hasSize(PeerCollector.MAX_SPANS_PER_PEER);
        assertThat(spans.get(0).attributes())
                .hasSizeLessThanOrEqualTo(PeerCollector.MAX_ATTRIBUTES_PER_SPAN)
                .doesNotContainKey("nothing");
        assertThat(spans.get(0).attributes().values())
                .allSatisfy(value -> assertThat(String.valueOf(value).length())
                        .isLessThanOrEqualTo(
                                PeerCollector.MAX_ATTRIBUTE_VALUE_CHARS));
    }

    @Test
    void peerDeadlineEnforcedEvenWhenFetcherIgnoresInterrupt() {
        String traceId = TraceParent.newTraceId();
        PeerCollector collector = new PeerCollector(
                List.of(new PeerCollector.Peer("slow", "http://slow:8080")),
                (peer, id) -> {
                    long end = System.currentTimeMillis() + 5_000;
                    while (System.currentTimeMillis() < end) {
                        try {
                            Thread.sleep(50);
                        } catch (InterruptedException ignored) {
                            // Deliberately uninterruptible.
                        }
                    }
                    return List.of();
                }, 200);
        long start = System.currentTimeMillis();
        var merged = collector.collect(traceId, List.of());
        assertThat(System.currentTimeMillis() - start).isLessThan(3_000);
        assertThat(merged.missingPeers()).containsExactly("slow");
    }

    @Test
    void sqlSanitizerQuotedIdentifiersBackslashAndRadixLiterals() {
        assertThat(SqlSanitizer.sanitize(
                "select \"email\" from \"users\" where id = 1"))
                .contains("\"email\"").contains("\"users\"");
        assertThat(SqlSanitizer.sanitize(
                "select \"ada@example.com\" from t"))
                .doesNotContain("ada@example.com");
        assertThat(SqlSanitizer.sanitize(
                "select [my secret col] from t"))
                .doesNotContain("secret");
        assertThat(SqlSanitizer.sanitize(
                "select * from t where x = 'a\\' , y = 'secret'"))
                .doesNotContain("secret");
        assertThat(SqlSanitizer.sanitize(
                "select * from t where a = 0b101010 and b = 0o777 and c = 0xFF"))
                .doesNotContain("101010").doesNotContain("777")
                .doesNotContain("FF");
    }

    @Test
    void restTemplateTracingFailureNeverBreaksHostCall() throws Exception {
        SpanStore store = new SpanStore(1000);
        TracingService broken = mock(TracingService.class);
        org.mockito.Mockito.doThrow(new RuntimeException("boom"))
                .when(broken).recordClientSpan(
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.anyInt(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.anyLong(),
                        org.mockito.ArgumentMatchers.anyLong());
        TracingRestTemplateInterceptor interceptor =
                new TracingRestTemplateInterceptor(broken);
        org.springframework.http.HttpRequest request =
                mock(org.springframework.http.HttpRequest.class);
        when(request.getHeaders()).thenReturn(new HttpHeaders());
        when(request.getMethod()).thenReturn(HttpMethod.GET);
        when(request.getURI()).thenReturn(URI.create("http://peer:8080/x"));
        ClientHttpResponse response =
                new MockClientHttpResponse(new byte[0], HttpStatus.OK);
        ClientHttpRequestExecution execution = (req, body) -> response;

        TraceContextHolder.push(new TraceContext(TraceParent.newTraceId(),
                TraceParent.newSpanId(), null, true, null));
        try {
            assertThat(interceptor.intercept(request, new byte[0], execution))
                    .isSameAs(response);
        } finally {
            TraceContextHolder.clear();
        }
        assertThat(store.size()).isZero();
    }

    @Test
    void webClientRetryGetsFreshSpanAndCancellationRecorded() {
        SpanStore store = new SpanStore(1000);
        TracingService service = service(1.0, store);
        TracingWebClientFilter filter = new TracingWebClientFilter(service);
        TraceContextHolder.push(new TraceContext(TraceParent.newTraceId(),
                TraceParent.newSpanId(), null, true, null));
        try {
            AtomicInteger attempts = new AtomicInteger();
            var request = org.springframework.web.reactive.function.client
                    .ClientRequest.create(HttpMethod.GET,
                            URI.create("http://peer:8080/x")).build();
            ClientResponse ok = ClientResponse.create(HttpStatus.OK).build();
            filter.filter(request, req -> attempts.incrementAndGet() == 1
                            ? Mono.error(new IOException("down"))
                            : Mono.just(ok))
                    .retry(1)
                    .block();
            List<Span> clientSpans = store.snapshot().stream()
                    .filter(span -> "client".equals(span.kind())).toList();
            assertThat(clientSpans).hasSize(2);
            assertThat(clientSpans.get(0).spanId())
                    .isNotEqualTo(clientSpans.get(1).spanId());

            Disposable subscription = filter.filter(request,
                    req -> Mono.never()).subscribe();
            subscription.dispose();
            assertThat(store.snapshot())
                    .anySatisfy(span -> assertThat(span.attributes())
                            .containsEntry("error.type", "cancelled"));
        } finally {
            TraceContextHolder.clear();
        }
    }
}
