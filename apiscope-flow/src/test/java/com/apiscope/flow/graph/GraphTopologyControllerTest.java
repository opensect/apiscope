package com.apiscope.flow.graph;

import com.apiscope.flow.guard.LoopbackAccessGuard;
import com.apiscope.flow.tracing.PeerCollector;
import com.apiscope.flow.tracing.Span;
import com.apiscope.flow.tracing.SpanStore;
import com.apiscope.flow.tracing.TracingProperties;
import com.apiscope.flow.tracing.TracingService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GraphTopologyControllerTest {

    private static final long NOW = 10_000_000L;

    private final SpanStore store = new SpanStore(1000);
    private final TracingProperties properties = new TracingProperties(
            true, "payment", List.of("billing=http://billing.internal:8080"),
            null, 1.0, 1000, 2);
    private final TracingService service = new TracingService(properties, store, null);
    private final GraphTopologyController controller = new GraphTopologyController(
            service, new PeerCollector(properties), GraphSettings.defaults(),
            new LoopbackAccessGuard(false, "APIScope graph"), () -> NOW);

    private HttpServletRequest caller(String remoteAddr) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRemoteAddr()).thenReturn(remoteAddr);
        return request;
    }

    private void addSpans() {
        store.add(new Span("trace-1", "0000000000000001", null, "payment",
                "GET /api/pay", "server", NOW - 1000, NOW - 920, 80, "ok",
                Map.of()));
        store.add(new Span("trace-1", "0000000000000002", "0000000000000001",
                "payment", "GET billing", "client", NOW - 990, NOW - 960, 30,
                "ok", Map.of("server.address", "billing.internal",
                        "server.port", 8080, "peer.service", "billing")));
    }

    @Test
    void topologyShapeForLoopbackCaller() {
        addSpans();
        var response = controller.topology(null, caller("127.0.0.1"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        TopologyResponse body = (TopologyResponse) response.getBody();
        assertThat(body.generatedAtEpochMs()).isEqualTo(NOW);
        assertThat(body.windowMinutes()).isEqualTo(60);
        assertThat(body.windowOptionsMinutes()).containsExactly(5, 15, 60, 360);
        assertThat(body.refreshSeconds()).isEqualTo(5);
        assertThat(body.localService()).isEqualTo("payment");
        assertThat(body.nodes()).extracting(GraphNode::id)
                .containsExactly("payment", "billing");
        assertThat(body.edges()).hasSize(1);
        assertThat(body.truncated()).isFalse();
        assertThat(body.warnings()).isEmpty();
    }

    @Test
    void nodeAndEdgeTracesShapes() {
        addSpans();

        var nodeResponse = controller.node("billing", "15", caller("127.0.0.1"));
        assertThat(nodeResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        NodeDetailResponse node = (NodeDetailResponse) nodeResponse.getBody();
        assertThat(node.service()).isEqualTo("billing");
        assertThat(node.windowMinutes()).isEqualTo(15);
        assertThat(node.requests()).isEqualTo(1);
        assertThat(node.recentTraces()).extracting(TraceSummary::traceId)
                .containsExactly("trace-1");

        var edgeResponse = controller.edgeTraces(
                "payment", "billing", null, caller("127.0.0.1"));
        assertThat(edgeResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        EdgeTracesResponse edge = (EdgeTracesResponse) edgeResponse.getBody();
        assertThat(edge.source()).isEqualTo("payment");
        assertThat(edge.target()).isEqualTo("billing");
        assertThat(edge.windowMinutes()).isEqualTo(60);
        assertThat(edge.traces()).extracting(TraceSummary::traceId)
                .containsExactly("trace-1");
    }

    @Test
    void nonLoopbackCallersAreForbiddenEverywhere() {
        addSpans();
        HttpServletRequest remote = caller("203.0.113.10");

        assertThat(controller.topology(null, remote).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(controller.node("payment", null, remote).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(controller.edgeTraces("payment", "billing", null, remote)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(controller.topology(null, remote).getBody().toString())
                .contains("loopback");
    }

    @Test
    void validationAndWindowClamping() {
        HttpServletRequest local = caller("127.0.0.1");

        assertThat(controller.node(" ", null, local).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(controller.node(null, null, local).getBody().toString())
                .contains("service is required");
        assertThat(controller.edgeTraces("payment", "", null, local)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(controller.topology("soon", local).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(controller.topology("soon", local).getBody().toString())
                .contains("windowMinutes must be a whole number");

        TopologyResponse clampedHigh = (TopologyResponse)
                controller.topology("99999", local).getBody();
        assertThat(clampedHigh.windowMinutes()).isEqualTo(10080);
        TopologyResponse clampedLow = (TopologyResponse)
                controller.topology("0", local).getBody();
        assertThat(clampedLow.windowMinutes()).isEqualTo(1);
    }
}
