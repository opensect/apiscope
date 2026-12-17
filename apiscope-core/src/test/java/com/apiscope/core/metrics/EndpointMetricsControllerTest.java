package com.apiscope.core.metrics;

import com.apiscope.core.scanner.ApiEndpointMetadata;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.metrics.MetricsEndpoint;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EndpointMetricsControllerTest {

    private final MetricsEndpoint metrics = mock(MetricsEndpoint.class);

    @SuppressWarnings("unchecked")
    private EndpointMetricsController controller() {
        ObjectProvider<MetricsEndpoint> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(metrics);
        ApiEndpointMetadata endpoint = new ApiEndpointMetadata(
                "/api/users/{id}", "GET", "UserController", "getUser", "Get",
                List.of("id"), List.of(), List.of(), null, null);
        return new EndpointMetricsController(provider, () -> List.of(endpoint));
    }

    @Test
    void arbitraryUriOrMethodIsNotProbed() {
        EndpointMetricsController controller = controller();

        assertThat(controller.getMetrics("/actuator/env", "GET").getBody())
                .containsEntry("available", false);
        assertThat(controller.getMetrics("/api/users/{id}", "FETCH").getBody())
                .containsEntry("available", false);
        assertThat(controller.getMetrics("/api/users/{id}", "DELETE").getBody())
                .containsEntry("available", false);
        verify(metrics, never()).metric(anyString(), anyList());
    }

    @Test
    void scannedPatternWithLowercaseMethodIsNormalised() {
        when(metrics.metric(anyString(), anyList())).thenReturn(null);

        var response = controller().getMetrics("/api/users/{id}", "get");

        assertThat(response.getBody()).containsEntry("available", false);
        verify(metrics).metric("http.server.requests",
                List.of("uri:/api/users/{id}", "method:GET"));
    }

    @Test
    void providerFailureReportsUnavailable() {
        @SuppressWarnings("unchecked")
        ObjectProvider<MetricsEndpoint> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable())
                .thenThrow(new IllegalStateException("ambiguous bean"));
        ApiEndpointMetadata endpoint = new ApiEndpointMetadata(
                "/api/users/{id}", "GET", "UserController", "getUser", "Get",
                List.of("id"), List.of(), List.of(), null, null);
        EndpointMetricsController controller =
                new EndpointMetricsController(provider, () -> List.of(endpoint));

        assertThat(controller.getMetrics("/api/users/{id}", "GET").getBody())
                .containsEntry("available", false);
    }
}
