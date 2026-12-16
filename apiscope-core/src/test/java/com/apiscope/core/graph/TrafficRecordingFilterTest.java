package com.apiscope.core.graph;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

import static org.assertj.core.api.Assertions.assertThat;

class TrafficRecordingFilterTest {

    private MockHttpServletRequest request(String uri, String pattern) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        if (pattern != null) {
            request.setAttribute(
                    HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, pattern);
        }
        return request;
    }

    @Test
    void recordsMatchedPatternNotRawUrl() throws Exception {
        TrafficRecorder recorder = new TrafficRecorder(10, 180, 500);
        TrafficRecordingFilter filter = new TrafficRecordingFilter(recorder);
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = (req, res) ->
                ((MockHttpServletResponse) res).setStatus(200);

        filter.doFilter(request("/api/users/42", "/api/users/{id}"),
                response, chain);

        var snapshot = recorder.snapshot(60, System.currentTimeMillis());
        assertThat(snapshot.endpoints()).hasSize(1);
        assertThat(snapshot.endpoints().get(0).path()).isEqualTo("/api/users/{id}");
        assertThat(snapshot.endpoints().get(0).totalRequests()).isEqualTo(1);
    }

    @Test
    void skipsApiscopeActuatorAndUnmatchedRequests() throws Exception {
        TrafficRecorder recorder = new TrafficRecorder(10, 180, 500);
        TrafficRecordingFilter filter = new TrafficRecordingFilter(recorder);
        FilterChain chain = (req, res) -> { };

        filter.doFilter(request("/apiscope/api/graph/traffic",
                "/apiscope/api/graph/traffic"), new MockHttpServletResponse(), chain);
        filter.doFilter(request("/actuator/health", "/actuator/health"),
                new MockHttpServletResponse(), chain);
        filter.doFilter(request("/no/such/route", null),
                new MockHttpServletResponse(), chain);

        assertThat(recorder.snapshot(60, System.currentTimeMillis()).endpoints())
                .isEmpty();
    }

    @Test
    void serverErrorsAreCountedAndChainFailuresStillRecord() throws Exception {
        TrafficRecorder recorder = new TrafficRecorder(10, 180, 500);
        TrafficRecordingFilter filter = new TrafficRecordingFilter(recorder);
        FilterChain failing = (req, res) -> {
            ((MockHttpServletResponse) res).setStatus(500);
            throw new IllegalStateException("boom");
        };

        try {
            filter.doFilter(request("/api/orders", "/api/orders"),
                    new MockHttpServletResponse(), failing);
        } catch (IllegalStateException expected) {
            // The host exception must propagate untouched.
        }

        var endpoint = recorder.snapshot(60, System.currentTimeMillis())
                .endpoints().get(0);
        assertThat(endpoint.totalRequests()).isEqualTo(1);
        assertThat(endpoint.totalErrors()).isEqualTo(1);
    }
}
