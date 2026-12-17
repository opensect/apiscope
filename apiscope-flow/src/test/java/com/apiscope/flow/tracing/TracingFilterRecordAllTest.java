package com.apiscope.flow.tracing;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Ordinary traffic must produce server spans when record-all is on
 * (otherwise the Graph topology view is always empty), and must stay
 * untouched when it is off.
 */
class TracingFilterRecordAllTest {

    private final SpanStore store = new SpanStore(1000);
    private final TracingService service = new TracingService(
            new TracingProperties(true, "payment", List.of(), null, 1.0, 1000, 2),
            store, null);

    @AfterEach
    void clear() {
        TraceContextHolder.clear();
    }

    @Test
    void recordAllSpansOrdinaryTraffic() throws Exception {
        TracingFilter filter = new TracingFilter(service, true);
        MockHttpServletRequest request =
                new MockHttpServletRequest("GET", "/api/v1/orders/42");
        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(store.snapshot())
                .anyMatch(span -> span.kind().equals("server")
                        && span.serviceName().equals("payment"));
    }

    @Test
    void headerOnlyModeLeavesOrdinaryTrafficUntouched() throws Exception {
        TracingFilter filter = new TracingFilter(service, false);
        MockHttpServletRequest request =
                new MockHttpServletRequest("GET", "/api/v1/orders/42");
        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(store.snapshot()).isEmpty();
    }

    @Test
    void recordAllStillExcludesApiScopeAndActuator() throws Exception {
        TracingFilter filter = new TracingFilter(service, true);
        filter.doFilter(new MockHttpServletRequest("GET", "/apiscope/api/status"),
                new MockHttpServletResponse(), new MockFilterChain());
        filter.doFilter(new MockHttpServletRequest("GET", "/actuator/health"),
                new MockHttpServletResponse(), new MockFilterChain());
        assertThat(store.snapshot()).isEmpty();
    }

    @Test
    void encodedAndStaticAndLegacyPathsExcluded() throws Exception {
        TracingFilter filter = new TracingFilter(service, true);
        for (String path : List.of("/%61piscope/api/status",
                "/agentic-docs/index.html", "/static/app.js",
                "/assets/index-abc.css", "/favicon.ico",
                "/apiscope;foo/api/status")) {
            filter.doFilter(new MockHttpServletRequest("GET", path),
                    new MockHttpServletResponse(), new MockFilterChain());
        }
        assertThat(store.snapshot()).isEmpty();
    }

    @Test
    void unregisteredFlowTraceIdDoesNotTrace() throws Exception {
        TracingFilter filter = new TracingFilter(service, false,
                traceId -> false);
        MockHttpServletRequest request =
                new MockHttpServletRequest("GET", "/api/v1/orders/42");
        request.addHeader("X-Flow-Trace-Id", TraceParent.newTraceId());
        filter.doFilter(request, new MockHttpServletResponse(),
                new MockFilterChain());
        assertThat(store.snapshot()).isEmpty();
    }

    @Test
    void setupFailureDoesNotPopOuterContext() throws Exception {
        TracingService broken = org.mockito.Mockito.mock(TracingService.class);
        org.mockito.Mockito.when(broken.startServerContext(
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.anyBoolean()))
                .thenThrow(new IllegalStateException("boom"));
        TraceContext outer = new TraceContext(TraceParent.newTraceId(),
                TraceParent.newSpanId(), null, true, null);
        TraceContextHolder.push(outer);
        TracingFilter filter = new TracingFilter(broken, true);
        filter.doFilter(new MockHttpServletRequest("GET", "/api/x"),
                new MockHttpServletResponse(), new MockFilterChain());
        assertThat(TraceContextHolder.current()).isSameAs(outer);
    }
}
