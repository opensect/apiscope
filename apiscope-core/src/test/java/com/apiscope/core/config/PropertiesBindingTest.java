package com.apiscope.core.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Property binding and validation gaps: model-listing settings bind with
 * documented defaults, and out-of-range retrieval/tracing values fail
 * fast instead of silently misbehaving.
 */
class PropertiesBindingTest {

    private static ApiScopeProperties bind(MockEnvironment environment) {
        return Binder.get(environment)
                .bind("apiscope", Bindable.of(ApiScopeProperties.class))
                .orElseThrow(() -> new IllegalStateException("binding failed"));
    }

    @Test
    @DisplayName("model-listing settings bind from apiscope.llm.* properties")
    void modelsSettings_bind() {
        ApiScopeProperties properties = bind(new MockEnvironment()
                .withProperty("apiscope.llm.provider", "gemini")
                .withProperty("apiscope.llm.models-timeout-seconds", "25")
                .withProperty("apiscope.llm.models-page-size", "500"));

        assertThat(properties.llm().provider()).isEqualTo("gemini");
        assertThat(properties.llm().modelsTimeoutSeconds()).isEqualTo(25);
        assertThat(properties.llm().modelsPageSize()).isEqualTo(500);
    }

    @Test
    @DisplayName("model-listing settings default to 10s timeout and page size 100")
    void modelsSettings_defaults() {
        // One property present so the binder materialises the record with
        // defaults for everything else (as Boot does for the bean).
        ApiScopeProperties properties = bind(new MockEnvironment()
                .withProperty("apiscope.enabled", "true"));

        assertThat(properties.llm().modelsTimeoutSeconds()).isEqualTo(10);
        assertThat(properties.llm().modelsPageSize()).isEqualTo(100);
        assertThat(ApiScopeProperties.Llm.none().modelsTimeoutSeconds()).isEqualTo(10);
        assertThat(ApiScopeProperties.Llm.none().modelsPageSize()).isEqualTo(100);
    }

    @Test
    @DisplayName("retrieval min-score outside 0-1 is rejected")
    void retrievalMinScore_validated() {
        assertThatThrownBy(() -> new ApiScopeProperties.Retrieval(20, 1.5))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("min-score");
        assertThatThrownBy(() -> new ApiScopeProperties.Retrieval(20, -0.1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new ApiScopeProperties.Retrieval(20, 0.0).minScore()).isZero();
        assertThat(new ApiScopeProperties.Retrieval(20, 1.0).minScore()).isEqualTo(1.0);
    }

    @Test
    @DisplayName("tracing sampling ratio outside 0-1 is rejected; peers copy is immutable")
    void tracingSampling_validated() {
        assertThatThrownBy(() -> new ApiScopeProperties.Tracing(
                true, null, List.of(), null, 1.5, 10000, 2))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("sampling-ratio");

        ApiScopeProperties.Tracing tracing = new ApiScopeProperties.Tracing(
                true, "svc", List.of("http://peer:8080"), "secret", 0.5, 10000, 2);
        assertThatThrownBy(() -> tracing.peers().add("http://evil"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThat(tracing.toString()).doesNotContain("secret");
    }

    @Test
    @DisplayName("cors allowed origins copy is immutable and null becomes empty")
    void cors_immutable() {
        assertThat(new ApiScopeProperties.Cors(null).allowedOrigins()).isEmpty();
        ApiScopeProperties.Cors cors =
                new ApiScopeProperties.Cors(List.of("http://localhost:5173"));
        assertThatThrownBy(() -> cors.allowedOrigins().add("*"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("llm record normalises blank keys/models to null and lower-cases providers")
    void llm_normalisation() {
        ApiScopeProperties.Llm llm = new ApiScopeProperties.Llm(
                " Gemini ", " OLLAMA ", "  ", "", " model-x ", null, null, null);

        assertThat(llm.provider()).isEqualTo("gemini");
        assertThat(llm.embeddingProvider()).isEqualTo("ollama");
        assertThat(llm.apiKey()).isNull();
        assertThat(llm.embeddingApiKey()).isNull();
        assertThat(llm.chatModel()).isEqualTo("model-x");
    }
}
