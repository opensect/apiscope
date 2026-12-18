package com.apiscope.core.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for {@link ApiScopeProperties} defaults and normalisation.
 * No Spring context — plain Java, runs in milliseconds. AI settings are
 * only the connection to the separate AI service
 * ({@code apiscope.ai-service.*}); there are no provider/key properties
 * in Java.
 */
class ApiScopePropertiesTest {

    /** Convenience factory: creates properties with all defaults. */
    private ApiScopeProperties defaults() {
        return new ApiScopeProperties(
                true,
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(null), null
        );
    }

    @Test
    @DisplayName("default enabled is true")
    void defaults_enabled_isTrue() {
        assertThat(defaults().enabled()).isTrue();
    }

    @Test
    @DisplayName("AI service defaults: embedded mode, loopback base URL, no token")
    void defaults_aiService() {
        var ai = defaults().aiService();
        assertThat(ai.enabled()).isTrue();
        assertThat(ai.effectiveMode())
                .isEqualTo(ApiScopeProperties.AiService.Mode.EMBEDDED);
        assertThat(ai.embedded().lazy()).isFalse();
        assertThat(ai.embedded().installDependencies()).isTrue();
        assertThat(ai.baseUrl()).isEqualTo("http://127.0.0.1:8765");
        assertThat(ai.token()).isNull();
        assertThat(ai.connectTimeoutSeconds()).isEqualTo(2);
        assertThat(ai.readTimeoutSeconds()).isEqualTo(120);
        assertThat(ai.streamTimeoutSeconds()).isEqualTo(300);
        assertThat(ai.statusTimeoutSeconds()).isEqualTo(2);
        assertThat(ai.statusCacheSeconds()).isEqualTo(5);
        assertThat(ai.syncRetryInitialDelaySeconds()).isEqualTo(5);
        assertThat(ai.syncRetryMaxDelaySeconds()).isEqualTo(60);
        assertThat(ai.syncRetryMaxAttempts()).isZero();
    }

    @Test
    @DisplayName("default CORS allowed-origins is empty (same-origin only)")
    void defaults_cors_isEmptySameOriginOnly() {
        assertThat(defaults().cors().allowedOrigins()).isEmpty();
    }

    @Test
    @DisplayName("defaults: no trusted proxies (X-Forwarded-For never trusted) and no admin token")
    void defaults_trustedProxiesEmpty_adminTokenNull() {
        assertThat(defaults().rateLimit().trustedProxies()).isEmpty();
        assertThat(defaults().adminToken()).isNull();
        assertThat(new ApiScopeProperties.RateLimit(true, 20, null)
                .trustedProxies()).isEmpty();
    }

    @Test
    @DisplayName("custom CORS allowed origins are stored correctly")
    void customCors_isStoredCorrectly() {
        ApiScopeProperties.Cors cors = new ApiScopeProperties.Cors(
                List.of("https://myapp.com", "https://staging.myapp.com"));
        ApiScopeProperties props = new ApiScopeProperties(true,
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                cors, null);

        assertThat(props.cors().allowedOrigins())
                .containsExactlyInAnyOrder(
                        "https://myapp.com", "https://staging.myapp.com");
    }

    @Test
    @DisplayName("enabled=false is stored correctly")
    void enabled_false_isStoredCorrectly() {
        ApiScopeProperties props = new ApiScopeProperties(false,
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of("http://localhost:5173")),
                null);
        assertThat(props.enabled()).isFalse();
    }

    @Test
    @DisplayName("AI service record normalises blank token/URL and trailing slashes")
    void aiService_normalisation() {
        var ai = new ApiScopeProperties.AiService(true,
                " http://127.0.0.1:9999/// ", "  ",
                0, 0, 0, 0, -1, 0, 0, -3);
        assertThat(ai.baseUrl()).isEqualTo("http://127.0.0.1:9999");
        assertThat(ai.token()).isNull();
        // Zero/negative direct-construction values become the defaults.
        assertThat(ai.connectTimeoutSeconds()).isEqualTo(2);
        assertThat(ai.readTimeoutSeconds()).isEqualTo(120);
        assertThat(ai.syncRetryMaxAttempts()).isZero();

        var blank = new ApiScopeProperties.AiService(false, " ", null,
                2, 120, 300, 2, 5, 5, 60, 0);
        assertThat(blank.enabled()).isFalse();
        assertThat(blank.baseUrl()).isEqualTo("http://127.0.0.1:8765");
    }

    @Test
    @DisplayName("AI service toString masks the token and URL userinfo")
    void aiServiceToStringMasksSecrets() {
        var ai = new ApiScopeProperties.AiService(true,
                "https://user:pass@example.com", "secret-token",
                2, 120, 300, 2, 5, 5, 60, 0);
        assertThat(ai.toString())
                .doesNotContain("secret-token", "user:pass")
                .contains("***");
        assertThat(defaults().toString()).doesNotContain("secret-token");
    }

    @Test
    @DisplayName("NaN sampling ratio is rejected")
    void nanRangeValidation() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        new ApiScopeProperties.Tracing(false, null,
                                List.of(), null, Double.NaN, 10000, 2))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("custom base URL or token without mode migrates to external")
    void aiServiceModeMigration() {
        var custom = new ApiScopeProperties.AiService(true,
                "http://127.0.0.1:9999", null, 2, 120, 300, 2, 5, 5, 60, 0);
        assertThat(custom.effectiveMode())
                .isEqualTo(ApiScopeProperties.AiService.Mode.EXTERNAL);
        var disabled = new ApiScopeProperties.AiService(false,
                "http://127.0.0.1:8765", null, 2, 120, 300, 2, 5, 5, 60, 0);
        assertThat(disabled.effectiveMode())
                .isEqualTo(ApiScopeProperties.AiService.Mode.DISABLED);
    }
}

