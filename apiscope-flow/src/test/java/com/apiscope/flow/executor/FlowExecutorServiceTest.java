package com.apiscope.flow.executor;

import com.apiscope.flow.model.FlowRequest;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FlowExecutorServiceTest {

    private FlowRequest request(String method, String body, String auth) {
        return new FlowRequest(method, "/api/x", null, null, body, auth);
    }

    @Test
    void deleteBodyAllowedGetBodyRejected() {
        assertThatCode(() -> FlowExecutorService.validateBodyAndAuth(
                "DELETE", request("DELETE", "{\"id\":1}", null)))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> FlowExecutorService.validateBodyAndAuth(
                "GET", request("GET", "{}", null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cannot carry a body");
        assertThatCode(() -> FlowExecutorService.validateBodyAndAuth(
                "POST", request("POST", "", null)))
                .doesNotThrowAnyException();
    }

    @Test
    void authorizationHeaderValidated() {
        assertThatThrownBy(() -> FlowExecutorService.validateBodyAndAuth(
                "GET", request("GET", null, "Bearer ok\r\nInjected: yes")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("line breaks");
        assertThatThrownBy(() -> FlowExecutorService.validateBodyAndAuth(
                "GET", request("GET", null, "Bearer " + "x".repeat(9000))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("too long");
    }
}
