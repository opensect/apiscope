package com.apiscope.flow.testing;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestingAuditFixesTest {

    @Test
    void allApiscopeHeadersBlocked() {
        Map<String, String> filtered = TestingHeaderPolicy.filterRequestHeaders(
                Map.of("X-ApiScope-Admin-Token", "secret",
                        "X-ApiScope-Peer-Token", "secret",
                        "x-apiscope-anything", "secret",
                        "X-Flow-Trace-Id", "abc",
                        "X-Custom", "kept",
                        "Authorization", "Bearer token"));
        assertThat(filtered).containsKeys("X-Custom", "Authorization")
                .doesNotContainKeys("X-ApiScope-Admin-Token",
                        "X-ApiScope-Peer-Token", "x-apiscope-anything",
                        "X-Flow-Trace-Id");
    }

    @Test
    void bodyOnGetRejectedConsistentlyWithFlow() {
        DefaultTestingExecutor executor = new DefaultTestingExecutor(null, null);
        assertThatThrownBy(() -> executor.execute(new TestingExecuteRequest(
                "GET", "/api/users", null, null, null, "{\"x\":1}")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cannot carry a body");
        assertThatThrownBy(() -> executor.execute(new TestingExecuteRequest(
                "HEAD", "/api/users", null, null, null, "body")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cannot carry a body");
    }

    @Test
    void testingRequestToStringMasksSecrets() {
        TestingExecuteRequest request = new TestingExecuteRequest(
                "POST", "/api/login", null, null,
                Map.of("Authorization", "Bearer abc.def"),
                "{\"password\":\"hunter2\"}");
        assertThat(request.toString())
                .doesNotContain("abc.def").doesNotContain("hunter2");
    }
}
