package com.apiscope.core.status;

import com.apiscope.core.aiservice.AiServiceClient;
import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.scanner.EndpointRepository;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Status protection semantics: field names are the existing UI
 * contract; values must mean what they say when opt-outs are on.
 */
class StatusSemanticsTest {

    private ApiScopeStatusResponse status(boolean allowRemoteAdmin,
                                          boolean allowRemoteAccess,
                                          String adminToken) {
        EndpointRepository endpoints = mock(EndpointRepository.class);
        when(endpoints.getScannedEndpoints()).thenReturn(List.of());
        AiServiceClient aiService = mock(AiServiceClient.class);
        when(aiService.indexSnapshot()).thenReturn(
                new AiServiceClient.IndexSnapshot(true, false, null,
                        "down"));
        when(aiService.metricsSnapshot()).thenReturn(java.util.Map.of());
        var properties = new ApiScopeProperties(true,
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of()), adminToken,
                ApiScopeProperties.AiService.defaults(),
                ApiScopeProperties.Tracing.defaults(), List.of(), null,
                ApiScopeProperties.Index.defaults(),
                new ApiScopeProperties.Security(allowRemoteAdmin),
                ApiScopeProperties.Graph.defaults(),
                ApiScopeProperties.Ui.defaults());
        var environment = new MockEnvironment().withProperty(
                "apiscope.flow.allow-remote-access",
                Boolean.toString(allowRemoteAccess));
        return new ApiScopeStatusController(endpoints, aiService,
                properties, environment).status().getBody();
    }

    @Test
    void oneOptOutStillLeavesOtherGroupProtected() {
        var body = status(true, false, "token-123");
        assertThat(body.protection().mutatingEndpointsProtected()).isTrue();
        assertThat(body.protection().adminTokenConfigured()).isTrue();
        // Execute group still requires the token for remote callers.
        assertThat(body.adminTokenRequired()).isTrue();
    }

    @Test
    void bothOptOutsMeanNotProtectedAndTokenNotRequired() {
        var body = status(true, true, "token-123");
        assertThat(body.protection().mutatingEndpointsProtected())
                .isFalse();
        // Configured is still reported honestly...
        assertThat(body.protection().adminTokenConfigured()).isTrue();
        // ...but it is not required anywhere.
        assertThat(body.adminTokenRequired()).isFalse();
    }

    @Test
    void defaultIsProtected() {
        var body = status(false, false, null);
        assertThat(body.protection().mutatingEndpointsProtected()).isTrue();
        assertThat(body.protection().adminTokenConfigured()).isFalse();
        assertThat(body.adminTokenRequired()).isFalse();
    }
}
