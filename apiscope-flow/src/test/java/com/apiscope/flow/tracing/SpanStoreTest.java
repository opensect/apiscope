package com.apiscope.flow.tracing;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SpanStoreTest {

    private Span span(String traceId, String spanId, long start) {
        return new Span(traceId, spanId, null, "svc", "op", "server",
                start, start + 5, 5, "ok", Map.of());
    }

    @Test
    void retentionCapEvictsOldest() {
        SpanStore store = new SpanStore(100);
        String traceId = TraceParent.newTraceId();
        for (int i = 0; i < 150; i++) {
            store.add(span(traceId, String.format("%016x", i + 1), i));
        }

        assertThat(store.size()).isEqualTo(100);
        assertThat(store.byTraceId(traceId).get(0).startEpochMs()).isEqualTo(50);
    }

    @Test
    void byTraceIdFiltersAndSorts() {
        SpanStore store = new SpanStore(1000);
        String traceId = TraceParent.newTraceId();
        store.add(span(traceId, "0000000000000002", 20));
        store.add(span(TraceParent.newTraceId(), "0000000000000003", 10));
        store.add(span(traceId, "0000000000000001", 5));

        assertThat(store.byTraceId(traceId))
                .extracting(Span::spanId)
                .containsExactly("0000000000000001", "0000000000000002");
    }

    @Test
    void snapshotReturnsCopyOfAllSpansOldestFirst() {
        SpanStore store = new SpanStore(1000);
        String traceId = TraceParent.newTraceId();
        store.add(span(traceId, "0000000000000001", 10));
        store.add(span(TraceParent.newTraceId(), "0000000000000002", 20));

        var snapshot = store.snapshot();
        store.add(span(traceId, "0000000000000003", 30));

        assertThat(snapshot).extracting(Span::spanId)
                .containsExactly("0000000000000001", "0000000000000002");
        assertThat(store.size()).isEqualTo(3);
    }

    @Test
    void nullTraceOrSpanIdRejectedOnAdd() {
        SpanStore store = new SpanStore(1000);
        store.add(span(null, "0000000000000001", 10));
        store.add(span(TraceParent.newTraceId(), null, 10));
        store.add(null);
        assertThat(store.size()).isZero();
        assertThat(store.byTraceId(null)).isEmpty();
    }

    @Test
    void samplingRatioIsDeterministic() {
        TracingProperties half = new TracingProperties(
                true, null, java.util.List.of(), null, 0.5, 1000, 2);
        TracingService service = new TracingService(half, new SpanStore(1000), null);
        String traceId = TraceParent.newTraceId();

        assertThat(service.isSampled(traceId)).isEqualTo(service.isSampled(traceId));

        TracingProperties none = new TracingProperties(
                true, null, java.util.List.of(), null, 0.0, 1000, 2);
        assertThat(new TracingService(none, new SpanStore(1000), null)
                .isSampled(traceId)).isFalse();
    }
}
