package com.apiscope.flow.graph;

import com.apiscope.flow.tracing.Span;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class TopologyAggregatorTest {

    private static final long NOW = 10_000_000L;
    private final TopologyAggregator aggregator = new TopologyAggregator();
    private final GraphSettings settings = GraphSettings.defaults();
    private final AtomicInteger sequence = new AtomicInteger();

    private Span span(String traceId, String service, String operation, String kind,
                      long start, long duration, String status,
                      Map<String, Object> attributes) {
        return new Span(traceId, String.format("%016x", sequence.incrementAndGet()),
                null, service, operation, kind, start, start + duration, duration,
                status, attributes);
    }

    private Span server(String service, String operation, long start,
                        long duration, String status) {
        return span("trace-" + sequence.get(), service, operation, "server",
                start, duration, status, Map.of());
    }

    private Span client(String traceId, String service, String operation, long start,
                        long duration, String status, Map<String, Object> attributes) {
        return span(traceId, service, operation, "client", start, duration, status,
                attributes);
    }

    private GraphNode node(TopologyResponse topology, String id) {
        return topology.nodes().stream().filter(n -> n.id().equals(id))
                .findFirst().orElseThrow(() -> new AssertionError("no node " + id));
    }

    @Test
    void countsErrorsPercentilesAndEdges() {
        List<Span> spans = new ArrayList<>();
        // 20 server spans, durations 1..20 ms, 2 errors: avg 10.5,
        // nearest-rank p95 is the 19th value.
        for (int i = 1; i <= 20; i++) {
            spans.add(server("payment", "GET /api/pay", NOW - 1000, i,
                    i <= 2 ? "error" : "ok"));
        }
        Map<String, Object> external = Map.of(
                "server.address", "api.example.com", "server.port", 443);
        spans.add(client("t1", "payment", "GET api.example.com:443",
                NOW - 900, 100, "ok", external));
        spans.add(client("t2", "payment", "GET api.example.com:443",
                NOW - 800, 300, "error", external));
        spans.add(client("t3", "payment", "POST api.example.com:443",
                NOW - 700, 200, "ok", external));

        TopologyResponse topology = aggregator.topology(
                spans, settings, List.of(), "payment", 60, NOW);

        assertThat(topology.localService()).isEqualTo("payment");
        assertThat(topology.windowMinutes()).isEqualTo(60);
        assertThat(topology.windowOptionsMinutes()).containsExactly(5, 15, 60, 360);
        assertThat(topology.refreshSeconds()).isEqualTo(5);
        assertThat(topology.truncated()).isFalse();
        assertThat(topology.warnings()).isEmpty();
        // Local service first.
        assertThat(topology.nodes().get(0).id()).isEqualTo("payment");

        GraphNode payment = node(topology, "payment");
        assertThat(payment.kind()).isEqualTo("service");
        assertThat(payment.state()).isEqualTo("active");
        assertThat(payment.requests()).isEqualTo(20);
        assertThat(payment.errors()).isEqualTo(2);
        assertThat(payment.errorRate()).isEqualTo(0.1);
        assertThat(payment.avgMs()).isEqualTo(10.5);
        assertThat(payment.p95Ms()).isEqualTo(19);
        assertThat(payment.lastSeenEpochMs()).isEqualTo(NOW - 1000);

        GraphNode api = node(topology, "api.example.com:443");
        assertThat(api.kind()).isEqualTo("external");
        assertThat(api.requests()).isEqualTo(3);
        assertThat(api.errors()).isEqualTo(1);
        assertThat(api.avgMs()).isEqualTo(200.0);
        assertThat(api.p95Ms()).isEqualTo(300);

        assertThat(topology.edges()).hasSize(1);
        GraphEdge edge = topology.edges().get(0);
        assertThat(edge.source()).isEqualTo("payment");
        assertThat(edge.target()).isEqualTo("api.example.com:443");
        assertThat(edge.kind()).isEqualTo("http");
        assertThat(edge.id()).isEqualTo("payment->api.example.com:443:http");
        assertThat(edge.requests()).isEqualTo(3);
        assertThat(edge.operations()).extracting(OperationStats::operationName)
                .containsExactly("GET api.example.com:443", "POST api.example.com:443");
        assertThat(edge.operations().get(0).requests()).isEqualTo(2);
        assertThat(edge.operations().get(0).errors()).isEqualTo(1);
    }

    @Test
    void windowFiltersOldAndFutureSpans() {
        List<Span> spans = List.of(
                server("payment", "GET /old", NOW - 61 * 60_000L, 10, "ok"),
                server("payment", "GET /inside", NOW - 59 * 60_000L, 10, "ok"),
                server("payment", "GET /future", NOW + 1000, 10, "ok"));

        TopologyResponse topology = aggregator.topology(
                spans, settings, List.of(), "payment", 60, NOW);

        assertThat(node(topology, "payment").requests()).isEqualTo(1);
    }

    @Test
    void databaseNodesAndEdges() {
        List<Span> spans = List.of(
                span("t1", "payment", "SELECT orders", "db", NOW - 100, 5, "ok",
                        Map.of("db.system", "postgresql", "db.name", "orders")),
                span("t1", "payment", "SELECT orders", "db", NOW - 90, 15, "ok",
                        Map.of("db.system", "postgresql", "db.name", "orders")),
                span("t2", "payment", "db query", "db", NOW - 80, 3, "ok",
                        Map.of()));

        TopologyResponse topology = aggregator.topology(
                spans, settings, List.of(), "payment", 60, NOW);

        GraphNode db = node(topology, "db:postgresql.orders");
        assertThat(db.kind()).isEqualTo("database");
        assertThat(db.label()).isEqualTo("postgresql database");
        assertThat(db.requests()).isEqualTo(2);
        assertThat(db.avgMs()).isEqualTo(10.0);
        assertThat(node(topology, "db:unknown").label())
                .isEqualTo("unknown database");
        assertThat(topology.edges())
                .anySatisfy(edge -> {
                    assertThat(edge.target()).isEqualTo("db:postgresql.orders");
                    assertThat(edge.kind()).isEqualTo("db");
                    assertThat(edge.requests()).isEqualTo(2);
                });
    }

    @Test
    void peerLabelledClientSpanBecomesServiceNode() {
        Map<String, Object> attributes = Map.of(
                "server.address", "billing.internal", "server.port", 8080,
                "peer.service", "billing");
        List<Span> spans = List.of(
                client("t1", "payment", "GET billing", NOW - 100, 40, "ok",
                        attributes));

        TopologyResponse topology = aggregator.topology(
                spans, settings, List.of("billing", "users"), "payment", 60, NOW);

        GraphNode billing = node(topology, "billing");
        assertThat(billing.kind()).isEqualTo("service");
        assertThat(billing.state()).isEqualTo("active");
        assertThat(billing.requests()).isEqualTo(1);
        // The raw host never becomes a node, and the idle configured
        // peer still shows up as configured.
        assertThat(topology.nodes()).extracting(GraphNode::id)
                .containsExactlyInAnyOrder("payment", "billing", "users");
        assertThat(node(topology, "users").state()).isEqualTo("configured");
        assertThat(node(topology, "users").requests()).isZero();
        assertThat(topology.edges().get(0).target()).isEqualTo("billing");
    }

    @Test
    void emptyStoreStillReturnsLocalAndConfiguredPeers() {
        TopologyResponse topology = aggregator.topology(
                List.of(), settings, List.of("billing"), "payment", 15, NOW);

        assertThat(topology.nodes()).extracting(GraphNode::id)
                .containsExactly("payment", "billing");
        assertThat(node(topology, "payment").state()).isEqualTo("idle");
        assertThat(node(topology, "billing").state()).isEqualTo("configured");
        assertThat(topology.edges()).isEmpty();
        assertThat(topology.warnings()).anyMatch(w -> w.contains("No spans"));
    }

    @Test
    void nodeCapKeepsLocalAndBusiestAndDropsDanglingEdges() {
        GraphSettings capped = new GraphSettings(
                true, 60, List.of(60), 5, 10, 20);
        List<Span> spans = new ArrayList<>();
        spans.add(server("payment", "GET /api/pay", NOW - 1000, 10, "ok"));
        // 15 external targets with 1..15 requests each.
        for (int target = 1; target <= 15; target++) {
            for (int i = 0; i < target; i++) {
                spans.add(client("t" + target + "-" + i, "payment",
                        "GET host" + target + ":80", NOW - 500, 10, "ok",
                        Map.of("server.address", "host" + target,
                                "server.port", 80)));
            }
        }

        TopologyResponse topology = aggregator.topology(
                spans, capped, List.of(), "payment", 60, NOW);

        assertThat(topology.truncated()).isTrue();
        assertThat(topology.nodes()).hasSize(10);
        assertThat(topology.nodes().get(0).id()).isEqualTo("payment");
        assertThat(topology.nodes()).extracting(GraphNode::id)
                .contains("host15:80", "host7:80")
                .doesNotContain("host6:80", "host1:80");
        assertThat(topology.edges()).hasSize(9)
                .allSatisfy(edge -> assertThat(topology.nodes())
                        .extracting(GraphNode::id).contains(edge.target()));
        assertThat(topology.warnings()).anyMatch(w -> w.contains("max-nodes"));
    }

    @Test
    void operationBreakdownIsSortedAndCapped() {
        List<Span> spans = new ArrayList<>();
        Map<String, Object> attributes = Map.of(
                "server.address", "api.example.com", "server.port", 443);
        for (int op = 1; op <= 25; op++) {
            for (int i = 0; i < op; i++) {
                spans.add(client("t" + op + "-" + i, "payment", "OP" + op,
                        NOW - 100, 10, "ok", attributes));
            }
        }

        TopologyResponse topology = aggregator.topology(
                spans, settings, List.of(), "payment", 60, NOW);

        List<OperationStats> operations = topology.edges().get(0).operations();
        assertThat(operations).hasSize(TopologyAggregator.MAX_OPERATIONS);
        assertThat(operations.get(0).operationName()).isEqualTo("OP25");
        assertThat(operations.get(0).requests()).isEqualTo(25);
    }

    @Test
    void nodeDetailStatsOperationsAndRecentTraces() {
        List<Span> spans = new ArrayList<>();
        // Two traces through payment; the newer one errors downstream.
        spans.add(span("trace-old", "payment", "GET /api/pay", "server",
                NOW - 5000, 50, "ok", Map.of()));
        spans.add(span("trace-new", "payment", "GET /api/pay", "server",
                NOW - 1000, 80, "ok", Map.of()));
        spans.add(client("trace-new", "payment", "GET billing", NOW - 990, 30,
                "error", Map.of("server.address", "billing.internal",
                        "server.port", 8080, "peer.service", "billing")));
        spans.add(span("trace-other", "users", "GET /api/users", "server",
                NOW - 500, 10, "ok", Map.of()));

        NodeDetailResponse detail = aggregator.nodeDetail(
                spans, settings, List.of("billing"), "payment", "payment", 60, NOW);

        assertThat(detail.requests()).isEqualTo(2);
        assertThat(detail.operations()).extracting(OperationStats::operationName)
                .containsExactly("GET /api/pay");
        assertThat(detail.recentTraces()).extracting(TraceSummary::traceId)
                .containsExactly("trace-new", "trace-old");
        TraceSummary newest = detail.recentTraces().get(0);
        assertThat(newest.operationName()).isEqualTo("GET /api/pay");
        assertThat(newest.startEpochMs()).isEqualTo(NOW - 1000);
        assertThat(newest.durationMs()).isEqualTo(80);
        assertThat(newest.status()).isEqualTo("error");
        assertThat(newest.spanCount()).isEqualTo(2);

        // The peer node is found through its client spans.
        NodeDetailResponse billing = aggregator.nodeDetail(
                spans, settings, List.of("billing"), "payment", "billing", 60, NOW);
        assertThat(billing.kind()).isEqualTo("service");
        assertThat(billing.requests()).isEqualTo(1);
        assertThat(billing.errors()).isEqualTo(1);
        assertThat(billing.recentTraces()).extracting(TraceSummary::traceId)
                .containsExactly("trace-new");
        assertThat(billing.recentTraces().get(0).operationName())
                .isEqualTo("GET billing");

        // Unknown services return an empty state, not an error.
        NodeDetailResponse unknown = aggregator.nodeDetail(
                spans, settings, List.of(), "payment", "nope", 60, NOW);
        assertThat(unknown.requests()).isZero();
        assertThat(unknown.recentTraces()).isEmpty();
    }

    @Test
    void edgeTracesMatchSourceAndTargetOnly() {
        Map<String, Object> billing = Map.of(
                "server.address", "billing.internal", "server.port", 8080,
                "peer.service", "billing");
        List<Span> spans = List.of(
                client("t1", "payment", "GET billing", NOW - 3000, 20, "ok", billing),
                client("t2", "payment", "GET billing", NOW - 2000, 20, "ok", billing),
                client("t3", "users", "GET billing", NOW - 1000, 20, "ok", billing),
                span("t4", "payment", "SELECT orders", "db", NOW - 500, 5, "ok",
                        Map.of("db.system", "postgresql")));

        EdgeTracesResponse edge = aggregator.edgeTraces(
                spans, settings, "payment", "payment", "billing", 60, NOW);
        assertThat(edge.traces()).extracting(TraceSummary::traceId)
                .containsExactly("t2", "t1");

        EdgeTracesResponse dbEdge = aggregator.edgeTraces(
                spans, settings, "payment", "payment", "db:postgresql", 60, NOW);
        assertThat(dbEdge.traces()).extracting(TraceSummary::traceId)
                .containsExactly("t4");
    }

    @Test
    void recentTracesRespectConfiguredLimit() {
        GraphSettings limited = new GraphSettings(
                true, 60, List.of(60), 5, 200, 2);
        List<Span> spans = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            spans.add(span("trace-" + i, "payment", "GET /api/pay", "server",
                    NOW - (5 - i) * 1000L, 10, "ok", Map.of()));
        }

        NodeDetailResponse detail = aggregator.nodeDetail(
                spans, limited, List.of(), "payment", "payment", 60, NOW);

        assertThat(detail.recentTraces()).extracting(TraceSummary::traceId)
                .containsExactly("trace-4", "trace-3");
    }

    @Test
    void selfCallDoesNotDoubleCountNodeStats() {
        List<Span> spans = List.of(
                server("payment", "GET /api/pay", NOW - 1000, 10, "ok"),
                client("t1", "payment", "GET payment", NOW - 900, 5, "ok",
                        Map.of("peer.service", "payment",
                                "server.address", "localhost",
                                "server.port", 8080)));
        TopologyResponse topology = aggregator.topology(
                spans, settings, List.of(), "payment", 60, NOW);
        assertThat(node(topology, "payment").requests()).isEqualTo(1);
        assertThat(topology.edges()).hasSize(1);
        assertThat(topology.edges().get(0).id())
                .isEqualTo("payment->payment:http");
        assertThat(topology.edges().get(0).requests()).isEqualTo(1);
    }
}
