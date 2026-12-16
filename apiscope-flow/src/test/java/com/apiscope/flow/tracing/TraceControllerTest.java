package com.apiscope.flow.tracing;

import com.apiscope.flow.guard.LoopbackAccessGuard;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TraceControllerTest {

    private final SpanStore store = new SpanStore(1000);
    private final TracingProperties properties = new TracingProperties(
            true, "payment", List.of(), "peer-secret", 1.0, 1000, 2);
    private final TracingService service = new TracingService(properties, store, null);
    private final TraceController controller = new TraceController(
            service, new PeerCollector(List.of(), (peer, id) -> List.of()),
            properties, new LoopbackAccessGuard(false, "Flow tracer"));
    private final String traceId = TraceParent.newTraceId();

    private HttpServletRequest caller(String remoteAddr) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRemoteAddr()).thenReturn(remoteAddr);
        return request;
    }

    private void addSpan() {
        store.add(new Span(traceId, TraceParent.newSpanId(), null, "payment",
                "GET /api/pay", "server", 10, 20, 10, "ok", Map.of()));
    }

    @Test
    void mergedTraceForLoopbackCaller() {
        addSpan();
        var response = controller.trace(traceId, caller("127.0.0.1"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().toString()).contains("payment");
    }

    @Test
    void unknownTraceIs404AndNonLoopbackIs403() {
        assertThat(controller.trace(traceId, caller("127.0.0.1")).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        addSpan();
        assertThat(controller.trace(traceId, caller("203.0.113.10")).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(controller.trace("not-hex", caller("127.0.0.1")).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void peerSpansRequireTokenWhenConfigured() {
        addSpan();
        // Loopback alone is not enough once a token is configured.
        assertThat(controller.spans(traceId, null, caller("127.0.0.1")).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(controller.spans(traceId, "wrong", caller("10.0.0.5")).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        // Valid token suffices from a non-loopback peer.
        var response = controller.spans(traceId, "peer-secret", caller("10.0.0.5"));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().toString()).contains("payment");
    }
}
