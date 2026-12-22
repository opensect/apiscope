package com.apiscope.flow.graph;

import com.apiscope.flow.tracing.Span;
import com.apiscope.flow.tracing.TraceParent;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TopologyCapTest {

    @Test
    void distinctKeysCappedDuringBuild() {
        long now = System.currentTimeMillis();
        List<Span> spans = new ArrayList<>();
        for (int i = 0; i < TopologyAggregator.MAX_BUILD_NODES + 500; i++) {
            spans.add(new Span(TraceParent.newTraceId(),
                    String.format("%016x", i + 1), null, "svc-" + i,
                    "GET /op-" + i, "server", now - 1000, now - 900, 100,
                    "ok", Map.of()));
        }
        TopologyResponse response = new TopologyAggregator().topology(
                spans, GraphSettings.defaults(), List.of(), "local", 60, now);
        assertThat(response.nodes())
                .hasSizeLessThanOrEqualTo(GraphSettings.defaults().maxNodes());
        assertThat(response.truncated()).isTrue();
    }

    @Test
    void operationBreakdownAndDurationsBounded() {
        long now = System.currentTimeMillis();
        List<Span> spans = new ArrayList<>();
        for (int i = 0; i < 5_000; i++) {
            spans.add(new Span(TraceParent.newTraceId(),
                    String.format("%016x", i + 1), null, "local",
                    "GET /op-" + i, "server", now - 1000, now - 990, 10,
                    "ok", Map.of()));
        }
        NodeDetailResponse detail = new TopologyAggregator().nodeDetail(
                spans, GraphSettings.defaults(), List.of(), "local", "local",
                60, now);
        assertThat(detail.requests()).isEqualTo(5_000);
        assertThat(detail.avgMs()).isEqualTo(10.0);
        assertThat(detail.p95Ms()).isEqualTo(10);
        assertThat(detail.operations())
                .hasSizeLessThanOrEqualTo(TopologyAggregator.MAX_OPERATIONS);
    }
}
