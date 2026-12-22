package com.apiscope.flow.url;

import com.apiscope.flow.model.FlowRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BlockedPathAndRegexTest {

    private FlowUrlBuilder builder(String... properties) {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("server.port", "8080");
        for (int i = 0; i + 1 < properties.length; i += 2) {
            environment.withProperty(properties[i], properties[i + 1]);
        }
        return new FlowUrlBuilder(environment);
    }

    private FlowRequest request(String path) {
        return new FlowRequest("GET", path, null, null, null, null);
    }

    @Test
    void apiscopeAndActuatorTargetsRejectedInAllVariants() {
        List<String> blocked = List.of(
                "/apiscope",
                "/apiscope/api/flow/execute",
                "/apiscope/api/testing/execute",
                "/actuator",
                "/actuator/env",
                "/%61piscope/api/flow/execute",
                "/apiscope;jsessionid=1/api/flow/execute",
                "/actuator;/env",
                "/./apiscope/x",
                "/api/../apiscope/x",
                "/%2e%2e/apiscope/x",
                "/%252e%252e/apiscope/x",
                "/x/%2e%2e/%2e%2e/actuator/env",
                "/ACTUATOR/env",
                "/ApiScope/x",
                "/apiscope%2fapi%2fflow%2fexecute",
                "/%2fapiscope/x",
                "/apiscope./x");
        for (String path : blocked) {
            assertThatThrownBy(() -> builder().build(request(path)))
                    .as(path)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("APIScope or Actuator");
        }
        // Duplicate-slash variant is rejected by path syntax as well.
        assertThatThrownBy(() -> builder().build(request("//apiscope/x")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void blockedViaPathParamAndContextPath() {
        assertThatThrownBy(() -> builder().build(new FlowRequest(
                "GET", "/{x}/env", Map.of("x", "actuator"), null, null, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("APIScope or Actuator");

        FlowUrlBuilder ctx = builder("server.servlet.context-path", "/ctx");
        assertThatThrownBy(() -> ctx.build(request("/ctx/apiscope/x")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ctx.build(request("/apiscope/x")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ctx.build(request("/ctx/%61ctuator/env")))
                .isInstanceOf(IllegalArgumentException.class);
        // Ordinary endpoints under the context path still work.
        assertThat(ctx.build(request("/ctx/api/users")).getPath())
                .isEqualTo("/ctx/api/users");
    }

    @Test
    void similarButOrdinaryPathsAllowed() {
        assertThat(builder().build(request("/api/apiscope-status")).getPath())
                .isEqualTo("/api/apiscope-status");
        assertThat(builder().build(request("/apiscope-foo/x")).getPath())
                .isEqualTo("/apiscope-foo/x");
        assertThat(builder().build(request("/api/users")).getPath())
                .isEqualTo("/api/users");
    }

    @Test
    void catastrophicCallerRegexRejectedSafely() {
        String evil = "/api/{id:(a+)+$}";
        long start = System.currentTimeMillis();
        assertThatThrownBy(() -> builder().build(new FlowRequest(
                "GET", evil, Map.of("id", "a".repeat(40) + "b"),
                null, null, null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(System.currentTimeMillis() - start).isLessThan(5_000);

        String longRegex = "/api/{id:" + "a".repeat(200) + "}";
        assertThatThrownBy(() -> builder().build(new FlowRequest(
                "GET", longRegex, Map.of("id", "a"), null, null, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("too long");
    }

    @Test
    void flowRequestToStringMasksSecrets() {
        FlowRequest request = new FlowRequest("POST", "/api/login",
                Map.of("id", "42"), Map.of("q", "secret-query"),
                "{\"password\":\"hunter2\"}", "Bearer abc.def");
        assertThat(request.toString())
                .contains("/api/login")
                .doesNotContain("hunter2")
                .doesNotContain("abc.def")
                .doesNotContain("secret-query");
    }
}
