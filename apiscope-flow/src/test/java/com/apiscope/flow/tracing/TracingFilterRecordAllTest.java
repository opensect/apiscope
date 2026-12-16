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
}
