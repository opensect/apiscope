package com.apiscope.core.testing;

import com.apiscope.core.peers.AggregatedEndpointRepository;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.apiscope.core.testing.MockDataResponse.Values;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Service-aware mock-data lookup in a multi-service index. */
class MockServiceLookupTest {

    private final AtomicReference<ApiEndpointMetadata> generatedFor =
            new AtomicReference<>();

    private ApiEndpointMetadata users(String service) {
        return new ApiEndpointMetadata("/api/users", "GET", "UserController",
                "com.example", "handleUsers", "List " + service + " users",
                List.of(), List.of(), List.of(), null, List.of(), "UserResponse",
                false, false, service, List.of(), List.of(), List.of(), List.of());
    }

    @SuppressWarnings("unchecked")
    private MockDataController controller(List<ApiEndpointMetadata> endpoints,
                                          String localServiceName) {
        MockDataPort port = endpoint -> {
            generatedFor.set(endpoint);
            return new MockDataResponse("llm", "groq", "generated",
                    new Values(Map.of(), Map.of(), Map.of(), null));
        };
        AggregatedEndpointRepository aggregated =
                mock(AggregatedEndpointRepository.class);
        when(aggregated.localServiceName()).thenReturn(localServiceName);
        ObjectProvider<AggregatedEndpointRepository> provider =
                mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(aggregated);
        return new MockDataController(() -> endpoints, port, provider);
    }

    @Test
    void serviceNameSelectsThatServicesEndpoint() {
        // Peer listed first on purpose: the service name must still win.
        var controller = controller(
                List.of(users("billing"), users("payments")), "payments");

        var response = controller.mockData(
                new MockDataRequest("GET", "/api/users", "billing"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(generatedFor.get().serviceName()).isEqualTo("billing");
    }

    @Test
    void absentServiceNamePrefersLocalEndpoint() {
        var controller = controller(
                List.of(users("billing"), users("payments")), "payments");

        var response = controller.mockData(
                new MockDataRequest("GET", "/api/users"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(generatedFor.get().serviceName()).isEqualTo("payments");
    }

    @Test
    void unknownServiceNameIs404NotAnotherService() {
        var controller = controller(
                List.of(users("billing"), users("payments")), "payments");

        var response = controller.mockData(
                new MockDataRequest("GET", "/api/users", "shipping"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(generatedFor.get()).isNull();
    }

    @Test
    void blankServiceNameKeepsOldBehaviour() {
        var controller = controller(List.of(users(null)), "local");

        var response = controller.mockData(
                new MockDataRequest("GET", "/api/users", "  "));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(generatedFor.get()).isNotNull();
    }
}
