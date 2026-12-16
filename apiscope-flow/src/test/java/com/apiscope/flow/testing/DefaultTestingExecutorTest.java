package com.apiscope.flow.testing;

import com.apiscope.flow.url.FlowUrlBuilder;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class DefaultTestingExecutorTest {

    private record Fixture(DefaultTestingExecutor executor, MockRestServiceServer server) {}

    private Fixture fixture() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        FlowUrlBuilder urlBuilder = new FlowUrlBuilder(new StandardEnvironment());
        return new Fixture(new DefaultTestingExecutor(builder.build(), urlBuilder), server);
    }

    private TestingExecuteRequest request(String method, String path) {
        return new TestingExecuteRequest(method, path,
                Map.of("id", "1"), Map.of(), Map.of(), null);
    }

    @Test
    void executesAgainstOwnAppAndReturnsTargetResult() {
        Fixture f = fixture();
        f.server().expect(requestTo("http://127.0.0.1:8080/api/users/1"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer test"))
                .andRespond(withSuccess("{\"id\":1}", MediaType.APPLICATION_JSON)
                        .header("Set-Cookie", "session=abc"));

        TestingExecuteResponse response = f.executor().execute(new TestingExecuteRequest(
                "GET", "/api/users/{id}", Map.of("id", "1"), Map.of(),
                Map.of("Authorization", "Bearer test", "Cookie", "session=evil"), null));

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("{\"id\":1}");
        assertThat(response.truncated()).isFalse();
        assertThat(response.headers()).doesNotContainKey("set-cookie");
        f.server().verify();
    }

    @Test
    void targetErrorStatusIsStillAResult() {
        Fixture f = fixture();
        f.server().expect(requestTo("http://127.0.0.1:8080/api/users/1"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR)
                        .body("boom").contentType(MediaType.TEXT_PLAIN));

        TestingExecuteResponse response = f.executor().execute(request("GET", "/api/users/{id}"));

        assertThat(response.status()).isEqualTo(500);
        assertThat(response.body()).isEqualTo("boom");
    }

    @Test
    void ssrfPathsAreRejected() {
        Fixture f = fixture();
        assertThatThrownBy(() -> f.executor().execute(
                request("GET", "/@169.254.169.254/latest/meta-data/")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> f.executor().execute(
                request("GET", "//169.254.169.254/latest/meta-data/")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> f.executor().execute(
                request("GET", "http://169.254.169.254/")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void invalidMethodAndMissingPathParamRejected() {
        Fixture f = fixture();
        assertThatThrownBy(() -> f.executor().execute(request("TRACE", "/api/users/{id}")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> f.executor().execute(new TestingExecuteRequest(
                "GET", "/api/users/{id}", Map.of(), Map.of(), Map.of(), null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void connectionFailureMapsTo502Kind() {
        Fixture f = fixture();
        f.server().expect(requestTo("http://127.0.0.1:8080/api/users/1"))
                .andRespond(withException(new ConnectException("refused")));

        assertThatThrownBy(() -> f.executor().execute(request("GET", "/api/users/{id}")))
                .isInstanceOf(TestingExecutionException.class)
                .satisfies(ex -> assertThat(((TestingExecutionException) ex).kind())
                        .isEqualTo("connection"));
    }

    @Test
    void timeoutMapsToTimeoutKind() {
        Fixture f = fixture();
        f.server().expect(requestTo("http://127.0.0.1:8080/api/users/1"))
                .andRespond(withException(new SocketTimeoutException("read timed out")));

        assertThatThrownBy(() -> f.executor().execute(request("GET", "/api/users/{id}")))
                .isInstanceOf(TestingExecutionException.class)
                .satisfies(ex -> assertThat(((TestingExecutionException) ex).kind())
                        .isEqualTo("timeout"));
    }

    @Test
    void oversizedRequestBodyRejected() {
        Fixture f = fixture();
        String huge = "x".repeat(DefaultTestingExecutor.MAX_REQUEST_BODY_CHARS + 1);
        assertThatThrownBy(() -> f.executor().execute(new TestingExecuteRequest(
                "POST", "/api/users", Map.of(), Map.of(), Map.of(), huge)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
