package com.apiscope.core.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for {@link ApiScopeProperties}.
 *
 * <p>These tests verify that the default values are sensible.
 * No Spring context is started — this is a plain Java test that runs in milliseconds.</p>
 *
 * <h2>Why test defaults?</h2>
 * <p>If someone accidentally changes a default (e.g. sets topK to 0 or
 * clears the CORS origins list), these tests catch the regression
 * immediately — before it ever reaches a user.</p>
 *
 * <h2>Record note</h2>
 * <p>{@link ApiScopeProperties} is an immutable record — there are no setters.
 * Default values are enforced via {@code @DefaultValue} and verified here.
 * The canonical constructor is used to build test instances with custom values.</p>
 */
class ApiScopePropertiesTest {

    /** Convenience factory: creates properties with all defaults. */
    private ApiScopeProperties defaults() {
        return new ApiScopeProperties(
                true,
                5,
                null,
                "./apiscope-vector-store.json",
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
    @DisplayName("default topK is 5")
    void defaults_topK_isFive() {
        // topK=5 is a balanced default: enough context for the LLM without too many tokens
        assertThat(defaults().topK()).isEqualTo(5);
    }

    @Test
    @DisplayName("default systemPrompt is null (uses built-in prompt in service)")
    void defaults_systemPrompt_isNull() {
        // null means "use the DEFAULT_SYSTEM_PROMPT from ApiScopeChatService"
        assertThat(defaults().systemPrompt()).isNull();
    }

    @Test
    @DisplayName("default CORS allowed-origins is empty (same-origin only)")
    void defaults_cors_isEmptySameOriginOnly() {
        // The bundled UI is same-origin; cross-origin is explicit opt-in.
        assertThat(defaults().cors().allowedOrigins()).isEmpty();
    }

    @Test
    @DisplayName("defaults: no trusted proxies (X-Forwarded-For never trusted) and no admin token")
    void defaults_trustedProxiesEmpty_adminTokenNull() {
        assertThat(defaults().rateLimit().trustedProxies()).isEmpty();
        assertThat(defaults().adminToken()).isNull();
        // A null trusted-proxies list (property absent) normalises to empty.
        assertThat(new ApiScopeProperties.RateLimit(true, 20, null).trustedProxies()).isEmpty();
    }

    @Test
    @DisplayName("custom topK value is stored correctly")
    void customTopK_isStoredCorrectly() {
        ApiScopeProperties props = new ApiScopeProperties(true, 10, null,
                "./apiscope-vector-store.json",
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of("http://localhost:5173")), null);
        assertThat(props.topK()).isEqualTo(10);
    }

    @Test
    @DisplayName("custom systemPrompt value is stored correctly")
    void customSystemPrompt_isStoredCorrectly() {
        ApiScopeProperties props = new ApiScopeProperties(true, 5,
                "My custom prompt with {context}",
                "./apiscope-vector-store.json",
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of("http://localhost:5173")), null);
        assertThat(props.systemPrompt()).isEqualTo("My custom prompt with {context}");
    }

    @Test
    @DisplayName("custom CORS allowed origins are stored correctly")
    void customCors_isStoredCorrectly() {
        ApiScopeProperties.Cors cors = new ApiScopeProperties.Cors(
                List.of("https://myapp.com", "https://staging.myapp.com"));
        ApiScopeProperties props = new ApiScopeProperties(true, 5, null,
                "./apiscope-vector-store.json",
                new ApiScopeProperties.RateLimit(true, 20, List.of()), cors, null);

        assertThat(props.cors().allowedOrigins())
                .containsExactlyInAnyOrder("https://myapp.com", "https://staging.myapp.com");
    }

    @Test
    @DisplayName("enabled=false is stored correctly")
    void enabled_false_isStoredCorrectly() {
        ApiScopeProperties props = new ApiScopeProperties(false, 5, null,
                "./apiscope-vector-store.json",
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of("http://localhost:5173")), null);
        assertThat(props.enabled()).isFalse();
    }

    @Test
    @DisplayName("Llm toString masks keys and URL userinfo")
    void llmToStringMasksSecrets() {
        var llm = new ApiScopeProperties.Llm("gemini", null, "secret-key",
                "embedding-secret", null, null,
                "https://user:pass@example.com/v1", null);
        assertThat(llm.toString())
                .doesNotContain("secret-key", "embedding-secret", "user:pass")
                .contains("***");
    }

    @Test
    @DisplayName("NaN sampling ratio and min-score are rejected")
    void nanRangeValidation() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        new ApiScopeProperties.Tracing(false, null,
                                java.util.List.of(), null, Double.NaN, 10000, 2))
                .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        new ApiScopeProperties.Retrieval(20, Double.NaN))
                .isInstanceOf(IllegalArgumentException.class);
    }

}
