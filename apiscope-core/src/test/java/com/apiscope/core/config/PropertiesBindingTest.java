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
 * Property binding: {@code apiscope.ai-service.*} binds with documented
 * defaults, and out-of-range tracing values fail fast instead of
 * silently misbehaving.
 */
class PropertiesBindingTest {

    private static ApiScopeProperties bind(MockEnvironment environment) {
        return Binder.get(environment)
                .bind("apiscope", Bindable.of(ApiScopeProperties.class))
                .orElseThrow(() -> new IllegalStateException("binding failed"));
    }

    @Test
    @DisplayName("AI service settings bind from apiscope.ai-service.* properties")
    void aiServiceSettings_bind() {
        ApiScopeProperties properties = bind(new MockEnvironment()
                .withProperty("apiscope.ai-service.enabled", "false")
                .withProperty("apiscope.ai-service.mode", "external")
                .withProperty("apiscope.ai-service.embedded.lazy", "true")
                .withProperty("apiscope.ai-service.embedded.port", "9998")
                .withProperty("apiscope.ai-service.resilience.retry-max-attempts", "3")
                .withProperty("apiscope.ai-service.base-url",
                        "http://127.0.0.1:9999/")
                .withProperty("apiscope.ai-service.token", "shared-secret")
                .withProperty("apiscope.ai-service.connect-timeout-seconds", "3")
                .withProperty("apiscope.ai-service.read-timeout-seconds", "45")
                .withProperty("apiscope.ai-service.sync-retry-initial-delay-seconds", "7")
                .withProperty("apiscope.ai-service.sync-retry-max-delay-seconds", "90")
                .withProperty("apiscope.ai-service.sync-retry-max-attempts", "4"));

        var ai = properties.aiService();
        assertThat(ai.enabled()).isFalse();
        assertThat(ai.mode())
                .isEqualTo(ApiScopeProperties.AiService.Mode.EXTERNAL);
        assertThat(ai.embedded().lazy()).isTrue();
        assertThat(ai.embedded().port()).isEqualTo(9998);
        assertThat(ai.resilience().retryMaxAttempts()).isEqualTo(3);
        assertThat(ai.baseUrl()).isEqualTo("http://127.0.0.1:9999");
        assertThat(ai.token()).isEqualTo("shared-secret");
        assertThat(ai.connectTimeoutSeconds()).isEqualTo(3);
        assertThat(ai.readTimeoutSeconds()).isEqualTo(45);
        assertThat(ai.syncRetryInitialDelaySeconds()).isEqualTo(7);
        assertThat(ai.syncRetryMaxDelaySeconds()).isEqualTo(90);
        assertThat(ai.syncRetryMaxAttempts()).isEqualTo(4);
        assertThat(ai.toString()).doesNotContain("shared-secret");
    }

    @Test
    @DisplayName("corporate pip/wheelhouse and peer proxy settings bind")
    void corporateSettings_bind() {
        ApiScopeProperties properties = bind(new MockEnvironment()
                .withProperty("apiscope.ai-service.embedded.pip-index-url",
                        "https://pypi.internal.example/simple")
                .withProperty("apiscope.ai-service.embedded.pip-cert",
                        "/etc/ssl/corp-ca.pem")
                .withProperty("apiscope.ai-service.embedded.wheelhouse-dir",
                        "/opt/wheelhouse")
                .withProperty("apiscope.ai-service.embedded.offline",
                        "true")
                .withProperty("apiscope.peer-proxy",
                        "http://proxy.internal.example:3128")
                .withProperty("apiscope.peer-no-proxy",
                        ".internal.example,localhost"));
        var embedded = properties.aiService().embedded();
        assertThat(embedded.pipIndexUrl())
                .isEqualTo("https://pypi.internal.example/simple");
        assertThat(embedded.pipCert()).isEqualTo("/etc/ssl/corp-ca.pem");
        assertThat(embedded.wheelhouseDir()).isEqualTo("/opt/wheelhouse");
        assertThat(embedded.offline()).isTrue();
        assertThat(properties.peerProxy())
                .isEqualTo("http://proxy.internal.example:3128");
        assertThat(properties.peerNoProxy())
                .containsExactly(".internal.example", "localhost");
    }

    @Test
    @DisplayName("AI service settings default when only apiscope.enabled is set")
    void aiServiceSettings_defaults() {
        ApiScopeProperties properties = bind(new MockEnvironment()
                .withProperty("apiscope.enabled", "true"));

        assertThat(properties.aiService().enabled()).isTrue();
        assertThat(properties.aiService().baseUrl())
                .isEqualTo("http://127.0.0.1:8765");
        assertThat(properties.aiService().token()).isNull();
        assertThat(ApiScopeProperties.AiService.defaults().baseUrl())
                .isEqualTo("http://127.0.0.1:8765");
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
    @DisplayName("hardening caps bind from properties with safe defaults")
    void hardeningCaps_bind() {
        ApiScopeProperties properties = bind(new MockEnvironment()
                .withProperty("apiscope.ui.root-redirect-enabled", "false")
                .withProperty("apiscope.security.max-request-body-kb", "64")
                .withProperty("apiscope.ai-service.max-response-kb", "128")
                .withProperty("apiscope.ai-service.max-stream-response-kb", "256")
                .withProperty("apiscope.ai-service.sync-max-documents", "10")
                .withProperty("apiscope.ai-service.sync-max-document-text-chars", "1000")
                .withProperty("apiscope.ai-service.embedded.restart-stable-reset-seconds", "5")
                .withProperty("apiscope.ai-service.embedded.file-lock-timeout-seconds", "9")
                .withProperty("apiscope.ai-service.embedded.max-log-lines-per-second", "7")
                .withProperty("apiscope.index.peer-fetch-deadline-seconds", "3")
                .withProperty("apiscope.rate-limit.max-buckets", "42")
                .withProperty("apiscope.graph.traffic-max-total-buckets", "1000"));

        assertThat(properties.ui().rootRedirectEnabled()).isFalse();
        assertThat(properties.security().maxRequestBodyKb()).isEqualTo(64);
        assertThat(properties.aiService().maxResponseKb()).isEqualTo(128);
        assertThat(properties.aiService().maxStreamResponseKb())
                .isEqualTo(256);
        assertThat(properties.aiService().syncMaxDocuments()).isEqualTo(10);
        assertThat(properties.aiService().syncMaxDocumentTextChars())
                .isEqualTo(1000);
        assertThat(properties.aiService().embedded()
                .restartStableResetSeconds()).isEqualTo(5);
        assertThat(properties.aiService().embedded()
                .fileLockTimeoutSeconds()).isEqualTo(9);
        assertThat(properties.aiService().embedded()
                .maxLogLinesPerSecond()).isEqualTo(7);
        assertThat(properties.index().effectivePeerFetchDeadlineSeconds())
                .isEqualTo(3);
        assertThat(properties.rateLimit().maxBuckets()).isEqualTo(42);
        assertThat(properties.graph().trafficMaxTotalBuckets())
                .isEqualTo(1000);

        ApiScopeProperties defaults = bind(new MockEnvironment()
                .withProperty("apiscope.enabled", "true"));
        assertThat(defaults.ui().rootRedirectEnabled()).isTrue();
        assertThat(defaults.security().maxRequestBodyKb()).isEqualTo(4096);
        assertThat(defaults.index().effectivePeerFetchDeadlineSeconds())
                .isEqualTo(defaults.index().peerTimeoutSeconds());
    }
}
