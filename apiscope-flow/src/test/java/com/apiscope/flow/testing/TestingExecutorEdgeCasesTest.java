package com.apiscope.flow.testing;

import com.apiscope.flow.url.FlowUrlBuilder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * API Testing execute edge cases: redirects are results (never followed
 * into internal addresses), response truncation, input-size guards, and
 * body/content-type handling per method.
 */
class TestingExecutorEdgeCasesTest {

    private record Fixture(DefaultTestingExecutor executor, MockRestServiceServer server) {}

    private Fixture fixture(int maxResponseBytes) {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        return new Fixture(new DefaultTestingExecutor(builder.build(),
                new FlowUrlBuilder(new StandardEnvironment()),
                100_000, maxResponseBytes), server);
    }

    private static TestingExecuteRequest request(String method, String path,
                                                 Map<String, String> headers,
                                                 String body) {
        return new TestingExecuteRequest(method, path,
                Map.of(), Map.of(), headers, body);
    }

    @Test
    @DisplayName("302 redirect is returned as the result, never followed")
    void redirect_notFollowed() {
        Fixture f = fixture(256 * 1024);
        f.server().expect(requestTo("http://127.0.0.1:8080/api/old"))
                .andRespond(withStatus(HttpStatus.FOUND)
                        .header("Location", "http://169.254.169.254/latest/meta-data/"));

        TestingExecuteResponse response =
                f.executor().execute(request("GET", "/api/old", Map.of(), null));

        assertThat(response.status()).isEqualTo(302);
        f.server().verify(); // exactly one request: the redirect target was not called
    }

    @Test
    @DisplayName("oversized response body is truncated at the configured cap and flagged")
    void oversizedResponse_truncated() {
        Fixture f = fixture(10);
        f.server().expect(requestTo("http://127.0.0.1:8080/api/big"))
                .andRespond(withSuccess("0123456789ABCDEF", MediaType.TEXT_PLAIN));

        TestingExecuteResponse response =
                f.executor().execute(request("GET", "/api/big", Map.of(), null));

        assertThat(response.truncated()).isTrue();
        assertThat(response.body()).isEqualTo("0123456789");
    }

    @Test
    @DisplayName("response exactly at the cap is not flagged truncated")
    void responseAtCap_notTruncated() {
        Fixture f = fixture(10);
        f.server().expect(requestTo("http://127.0.0.1:8080/api/exact"))
                .andRespond(withSuccess("0123456789", MediaType.TEXT_PLAIN));

        TestingExecuteResponse response =
                f.executor().execute(request("GET", "/api/exact", Map.of(), null));

        assertThat(response.truncated()).isFalse();
        assertThat(response.body()).hasSize(10);
    }

    @Test
    @DisplayName("too many params or headers is rejected before any request")
    void inputSizeGuards() {
        Fixture f = fixture(1024);
        Map<String, String> manyParams = new HashMap<>();
        for (int i = 0; i < 101; i++) manyParams.put("p" + i, "v");
        assertThatThrownBy(() -> f.executor().execute(new TestingExecuteRequest(
                "GET", "/api/x", Map.of(), manyParams, Map.of(), null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("queryParams");

        Map<String, String> manyHeaders = new HashMap<>();
        for (int i = 0; i < 51; i++) manyHeaders.put("X-H-" + i, "v");
        assertThatThrownBy(() -> f.executor().execute(
                request("GET", "/api/x", manyHeaders, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("headers");
        f.server().verify();
    }

    @Test
    @DisplayName("POST body gets JSON content type by default; explicit type is kept")
    void bodyContentTypeHandling() {
        Fixture f = fixture(1024);
        f.server().expect(requestTo("http://127.0.0.1:8080/api/orders"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Content-Type", "application/json"))
                .andExpect(content().json("{\"sku\":\"A-1\"}"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        f.server().expect(requestTo("http://127.0.0.1:8080/api/orders"))
                .andExpect(header("Content-Type", "text/plain"))
                .andRespond(withSuccess("ok", MediaType.TEXT_PLAIN));

        f.executor().execute(request("POST", "/api/orders", Map.of(),
                "{\"sku\":\"A-1\"}"));
        f.executor().execute(request("POST", "/api/orders",
                Map.of("Content-Type", "text/plain"), "plain-body"));
        f.server().verify();
    }

    @Test
    @DisplayName("lowercase method is normalised; blank method/path rejected")
    void methodNormalisationAndValidation() {
        Fixture f = fixture(1024);
        f.server().expect(requestTo("http://127.0.0.1:8080/api/users"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

        assertThat(f.executor().execute(request(" get ", "/api/users", Map.of(), null))
                .status()).isEqualTo(200);
        assertThatThrownBy(() -> f.executor().execute(request(" ", "/api/users",
                Map.of(), null))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> f.executor().execute(request("GET", " ",
                Map.of(), null))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> f.executor().execute(null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
