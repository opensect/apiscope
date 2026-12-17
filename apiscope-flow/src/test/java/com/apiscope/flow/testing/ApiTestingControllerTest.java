package com.apiscope.flow.testing;

import com.apiscope.flow.guard.MutatingAccessGuard;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ApiTestingControllerTest {

    private final TestingExecutor executor = request -> {
        if ("TRACE".equals(request.httpMethod())) {
            throw new IllegalArgumentException("Unsupported httpMethod: TRACE");
        }
        if ("/down".equals(request.path())) {
            throw new TestingExecutionException("connection", "Could not connect");
        }
        if ("/busy".equals(request.path())) {
            throw new TestingExecutionException("busy", "Too many test requests");
        }
        return new TestingExecuteResponse(200, 3, Map.of(), "{}", false);
    };

    private HttpServletRequest caller(String remoteAddr) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRemoteAddr()).thenReturn(remoteAddr);
        return request;
    }

    private TestingExecuteRequest request(String method, String path) {
        return new TestingExecuteRequest(method, path, Map.of(), Map.of(), Map.of(), null);
    }

    @Test
    void loopbackCallerCanExecute() {
        ApiTestingController controller = new ApiTestingController(
                executor, new MutatingAccessGuard("API testing", false, null, List.of()));

        ResponseEntity<?> response = controller.execute(
                request("GET", "/api/users"), caller("127.0.0.1"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void nonLoopbackCallerGets403() {
        ApiTestingController controller = new ApiTestingController(
                executor, new MutatingAccessGuard("API testing", false, null, List.of()));

        ResponseEntity<?> response = controller.execute(
                request("GET", "/api/users"), caller("203.0.113.10"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody().toString()).contains("allow-remote-access");
    }

    @Test
    void remoteAccessOptInAllowsNonLoopback() {
        ApiTestingController controller = new ApiTestingController(
                executor, new MutatingAccessGuard("API testing", true, null, List.of()));

        ResponseEntity<?> response = controller.execute(
                request("GET", "/api/users"), caller("203.0.113.10"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void remoteCallerWithValidAdminTokenCanExecute() {
        ApiTestingController controller = new ApiTestingController(
                executor, new MutatingAccessGuard(
                        "API testing", false, "s3cret", List.of()));
        HttpServletRequest remote = caller("203.0.113.10");
        when(remote.getHeader(MutatingAccessGuard.ADMIN_TOKEN_HEADER))
                .thenReturn("s3cret");

        ResponseEntity<?> response = controller.execute(
                request("GET", "/api/users"), remote);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void invalidRequestGets400AndUnreachableGets502() {
        ApiTestingController controller = new ApiTestingController(
                executor, new MutatingAccessGuard("API testing", false, null, List.of()));

        assertThat(controller.execute(request("TRACE", "/api/users"), caller("127.0.0.1"))
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        ResponseEntity<?> down = controller.execute(
                request("GET", "/down"), caller("127.0.0.1"));
        assertThat(down.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(down.getBody().toString()).contains("connection");
    }

    @Test
    void busyGets429WithKindField() {
        ApiTestingController controller = new ApiTestingController(
                executor, new MutatingAccessGuard("API testing", false, null, List.of()));
        ResponseEntity<?> busy = controller.execute(
                request("GET", "/busy"), caller("127.0.0.1"));
        assertThat(busy.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(busy.getBody().toString()).contains("kind=busy");
    }
}
