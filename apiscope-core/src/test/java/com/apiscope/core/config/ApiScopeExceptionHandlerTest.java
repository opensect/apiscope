package com.apiscope.core.config;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;

class ApiScopeExceptionHandlerTest {

    private final ApiScopeExceptionHandler handler = new ApiScopeExceptionHandler();

    @Test
    void methodNotAllowedKeepsAllowHeaderAndDetail() {
        var ex = new HttpRequestMethodNotSupportedException(
                "DELETE", java.util.List.of("GET", "POST"));

        var response = handler.handleGenericErrors(ex);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED);
        assertThat(response.getHeaders().getAllow())
                .contains(HttpMethod.GET, HttpMethod.POST);
        assertThat(response.getBody()).containsEntry("kind", "client-error");
        assertThat(response.getBody().get("error")).contains("DELETE");
    }

    @Test
    void responseStatusDetailAndHeadersPreserved() {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        var ex = new ResponseStatusException(
                HttpStatus.UNAUTHORIZED, "Log in first.") {
            @Override
            public HttpHeaders getHeaders() {
                return headers;
            }
        };

        var response = handler.handleGenericErrors(ex);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE))
                .isEqualTo("Bearer");
        assertThat(response.getBody()).containsEntry("error", "Log in first.");
    }

    @Test
    void unexpectedErrorIsGenericWithKind() {
        var response = handler.handleGenericErrors(
                new IllegalStateException("internal detail with /path"));

        assertThat(response.getStatusCode())
                .isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(response.getBody()).containsEntry("kind", "server-error");
        assertThat(response.getBody().get("error"))
                .doesNotContain("internal detail");
    }
}
