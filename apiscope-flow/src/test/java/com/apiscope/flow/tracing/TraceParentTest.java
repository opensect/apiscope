package com.apiscope.flow.tracing;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TraceParentTest {

    @Test
    void parsesValidTraceparent() {
        var parsed = TraceParent.parse(
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");

        assertThat(parsed).isPresent();
        assertThat(parsed.get().traceId()).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
        assertThat(parsed.get().parentSpanId()).isEqualTo("00f067aa0ba902b7");
        assertThat(parsed.get().sampled()).isTrue();
    }

    @Test
    void unsampledFlagIsRespected() {
        var parsed = TraceParent.parse(
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-00");
        assertThat(parsed).isPresent();
        assertThat(parsed.get().sampled()).isFalse();
    }

    @Test
    void invalidHeadersYieldEmpty() {
        assertThat(TraceParent.parse(null)).isEmpty();
        assertThat(TraceParent.parse("")).isEmpty();
        assertThat(TraceParent.parse("garbage")).isEmpty();
        assertThat(TraceParent.parse(
                "ff-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01")).isEmpty();
        assertThat(TraceParent.parse(
                "00-00000000000000000000000000000000-00f067aa0ba902b7-01")).isEmpty();
        assertThat(TraceParent.parse(
                "00-4bf92f3577b34da6a3ce929d0e0e4736-0000000000000000-01")).isEmpty();
        assertThat(TraceParent.parse("00-xyz-00f067aa0ba902b7-01")).isEmpty();
        assertThat(TraceParent.parse(
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7")).isEmpty();
    }

    @Test
    void invalidHeaderStartsNewTraceInsteadOfCrashing() {
        TracingService service = new TracingService(
                TracingProperties.defaults(), new SpanStore(1000), null);

        TraceContext context = service.startServerContext("not-a-traceparent", null, null);

        assertThat(TraceParent.isValidTraceId(context.traceId())).isTrue();
        assertThat(context.parentSpanId()).isNull();
    }

    @Test
    void generatedIdsAreValidAndFormatRoundTrips() {
        String traceId = TraceParent.newTraceId();
        String spanId = TraceParent.newSpanId();
        assertThat(TraceParent.isValidTraceId(traceId)).isTrue();
        assertThat(TraceParent.isValidSpanId(spanId)).isTrue();

        var parsed = TraceParent.parse(TraceParent.format(traceId, spanId, true));
        assertThat(parsed).isPresent();
        assertThat(parsed.get().traceId()).isEqualTo(traceId);
        assertThat(parsed.get().parentSpanId()).isEqualTo(spanId);
    }
}
