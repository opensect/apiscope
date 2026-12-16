package com.apiscope.flow.controller;

import com.apiscope.flow.executor.FlowExecutorService;
import com.apiscope.flow.guard.FlowGuardSettings;
import com.apiscope.flow.guard.MutatingAccessGuard;
import com.apiscope.flow.model.FlowRequest;
import com.apiscope.flow.spi.TraceEmitterProvider;
import com.apiscope.flow.url.FlowUrlBuilder;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.net.URI;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Execute accepts loopback/token/login; the read-only trace stream keeps
 * the loopback-only guard, so an admin token must not broaden trace reads.
 */
class FlowControllerGuardTest {

    private final TraceEmitterProvider emitterProvider = mock(TraceEmitterProvider.class);
    private final FlowController controller = new FlowController(
            emitterProvider,
            mock(FlowExecutorService.class),
            urlBuilder(),
            new FlowGuardSettings(false, "s3cret", List.of()));

    private FlowUrlBuilder urlBuilder() {
        FlowUrlBuilder builder = mock(FlowUrlBuilder.class);
        when(builder.build(any())).thenReturn(URI.create("http://localhost/api/users"));
        return builder;
    }

    private HttpServletRequest caller(String remoteAddr, String tokenHeader) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRemoteAddr()).thenReturn(remoteAddr);
        when(request.getHeader(MutatingAccessGuard.ADMIN_TOKEN_HEADER))
                .thenReturn(tokenHeader);
        return request;
    }

    private FlowRequest flowRequest() {
        return new FlowRequest("GET", "/api/users", Map.of(), Map.of(), null, null);
    }

    @Test
    void remoteExecuteNeedsTokenLoopbackDoesNot() {
        assertThat(controller.execute(flowRequest(), caller("203.0.113.10", null))
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(controller.execute(flowRequest(), caller("203.0.113.10", "wrong"))
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(controller.execute(flowRequest(), caller("203.0.113.10", "s3cret"))
                .getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(controller.execute(flowRequest(), caller("127.0.0.1", null))
                .getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
    }

    @Test
    void adminTokenDoesNotBroadenTraceReadAccess() {
        assertThatThrownBy(() -> controller.trace(
                "abc", caller("203.0.113.10", "s3cret")))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);

        SseEmitter emitter = new SseEmitter();
        when(emitterProvider.attach("abc")).thenReturn(emitter);
        assertThat(controller.trace("abc", caller("127.0.0.1", null)))
                .isSameAs(emitter);
    }
}
