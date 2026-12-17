package com.apiscope.flow.tracing;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SamplingAndInboundTrustTest {

    private TracingService service(double ratio, SpanStore store) {
        return new TracingService(new TracingProperties(
                true, "svc", List.of(), null, ratio, 10000, 2), store, null);
    }

    @Test
    void samplingDistributionMatchesRatio() {
        TracingService service = service(0.1, new SpanStore(1000));
        int sampled = 0;
        int total = 20_000;
        for (int i = 0; i < total; i++) {
            // Deterministic spread of trace ids (splitmix64).
            long z = (i + 0x9E3779B97F4A7C15L) * 0xBF58476D1CE4E5B9L;
            z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
            z = z ^ (z >>> 31);
            String traceId = String.format("%016x%016x", z, i + 1L);
            if (service.isSampled(traceId)) sampled++;
        }
        double fraction = (double) sampled / total;
        assertThat(fraction).isBetween(0.08, 0.12);
    }

    @Test
    void nanSamplingRatioRejectedAndBoundsClamped() {
        assertThatThrownBy(() -> new TracingProperties(
                true, null, List.of(), null, Double.NaN, 1000, 2))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("sampling-ratio");
        TracingProperties clamped = new TracingProperties(
                true, null, List.of(), "  token  ", 0.5, Integer.MAX_VALUE, 999);
        assertThat(clamped.maxSpans()).isEqualTo(1_000_000);
        assertThat(clamped.peerTimeoutSeconds()).isEqualTo(30);
        assertThat(clamped.peerToken()).isEqualTo("token");
    }

    @Test
    void ratioZeroIgnoresInboundSampledFlag() {
        TracingService service = service(0.0, new SpanStore(1000));
        String traceId = TraceParent.newTraceId();
        String header = TraceParent.format(traceId, TraceParent.newSpanId(), true);
        TraceContext context = service.startServerContext(header, null, null);
        assertThat(context.traceId()).isEqualTo(traceId);
        assertThat(context.sampled()).isFalse();
    }

    @Test
    void unregisteredFlowTraceIdIgnored() {
        TracingService service = service(1.0, new SpanStore(1000));
        String forged = TraceParent.newTraceId();
        assertThat(service.startServerContext(null, null, forged).traceId())
                .isNotEqualTo(forged);
        assertThat(service.startServerContext(null, null, forged, true).traceId())
                .isEqualTo(forged);
    }

    @Test
    void unknownParentCannotInjectIntoExistingTrace() {
        SpanStore store = new SpanStore(1000);
        TracingService service = service(1.0, store);
        String victim = TraceParent.newTraceId();
        String victimSpan = TraceParent.newSpanId();
        store.add(new Span(victim, victimSpan, null, "svc", "GET /x",
                "server", 1, 2, 1, "ok", Map.of()));

        String forged = TraceParent.format(
                victim, TraceParent.newSpanId(), true);
        TraceContext injected = service.startServerContext(forged, null, null);
        assertThat(injected.traceId()).isNotEqualTo(victim);

        String known = TraceParent.format(victim, victimSpan, true);
        TraceContext joined = service.startServerContext(known, null, null);
        assertThat(joined.traceId()).isEqualTo(victim);
        assertThat(joined.parentSpanId()).isEqualTo(victimSpan);
    }

    @Test
    void firstHopIntoServiceJoinsTrace() {
        TracingService service = service(1.0, new SpanStore(1000));
        String traceId = TraceParent.newTraceId();
        String parent = TraceParent.newSpanId();
        TraceContext context = service.startServerContext(
                TraceParent.format(traceId, parent, true), null, null);
        assertThat(context.traceId()).isEqualTo(traceId);
        assertThat(context.sampled()).isTrue();
    }
}
