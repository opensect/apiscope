package com.apiscope.flow.url;

import com.apiscope.flow.model.FlowRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.net.URI;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FlowUrlBuilderTest {

    private FlowUrlBuilder builder(String... properties) {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("server.port", "8080");
        for (int i = 0; i + 1 < properties.length; i += 2) {
            environment.withProperty(properties[i], properties[i + 1]);
        }
        return new FlowUrlBuilder(environment);
    }

    private FlowRequest request(String path, Map<String, String> pathParams,
                                Map<String, String> queryParams) {
        return new FlowRequest("GET", path, pathParams, queryParams, null, null);
    }

    @Test
    void blankQueryValuesKept() {
        URI uri = builder().build(request("/api/search", null,
                Map.of("q", "", "page", "1")));
        assertThat(uri.getRawQuery()).contains("q=").contains("page=1");
    }

    @Test
    void regexTemplateAcceptedAndEnforced() {
        URI uri = builder().build(request("/api/users/{id:\\d{2}}",
                Map.of("id", "42"), null));
        assertThat(uri.getPath()).isEqualTo("/api/users/42");

        assertThatThrownBy(() -> builder().build(request(
                "/api/users/{id:\\d+}", Map.of("id", "abc"), null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("does not match");
    }

    @Test
    void contextPathExactMatchNotDoubled() {
        FlowUrlBuilder builder = builder(
                "server.servlet.context-path", "/ctx");
        assertThat(builder.build(request("/ctx", null, null)).getPath())
                .isEqualTo("/ctx");
        assertThat(builder.build(request("/ctx/api/x", null, null)).getPath())
                .isEqualTo("/ctx/api/x");
        assertThat(builder.build(request("/api/x", null, null)).getPath())
                .isEqualTo("/ctx/api/x");
    }

    @Test
    void lengthCapsEnforced() {
        assertThatThrownBy(() -> builder().build(
                request("/" + "a".repeat(600), null, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("too long");
        assertThatThrownBy(() -> builder().build(request("/api/x", null,
                Map.of("q", "v".repeat(600)))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("too long");
    }
}
