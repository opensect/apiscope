package com.apiscope.core.llm;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static com.apiscope.core.llm.TestProviderDefinitions.llm;
import static com.apiscope.core.llm.TestProviderDefinitions.resolve;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Provider resolution matrix gaps: key precedence, blank-env handling,
 * and per-side base-URL override isolation.
 */
class ProviderSettingsMatrixTest {

    @Test
    @DisplayName("chat api-key property beats env; embedding env beats chat-key fallback")
    void propertyKeyBeatsEnv() {
        // Documented precedence: chat api-key > env var; embedding
        // embedding-api-key > env var > chat api-key (same provider only).
        LlmSettings settings = resolve(
                llm("gemini", null, "property-key", null, null, null, null, null),
                Map.of("GEMINI_API_KEY", "env-key"));

        assertThat(settings.chat().apiKey()).isEqualTo("property-key");
        assertThat(settings.embedding().apiKey()).isEqualTo("env-key");
    }

    @Test
    @DisplayName("embedding-api-key property beats env and chat key")
    void embeddingKeyPrecedence() {
        LlmSettings settings = resolve(
                llm("gemini", null, "chat-key", "embedding-key",
                        null, null, null, null),
                Map.of("GEMINI_API_KEY", "env-key"));

        assertThat(settings.chat().apiKey()).isEqualTo("chat-key");
        assertThat(settings.embedding().apiKey()).isEqualTo("embedding-key");
    }

    @Test
    @DisplayName("blank environment variable counts as missing, not as a key")
    void blankEnvKey_isMissing() {
        LlmSettings settings = resolve(
                llm("groq", null, null, null, null, null, null, null),
                Map.of("GROQ_API_KEY", "   "));

        assertThat(settings.chat().apiKeyConfigured()).isFalse();
        assertThat(settings.chat().problem()).contains("GROQ_API_KEY");
    }

    @Test
    @DisplayName("base-url override applies to chat and same-provider embedding only")
    void baseUrlOverride_isolation() {
        LlmSettings same = resolve(llm("gemini", null, "k", null, null, null,
                "https://proxy.example/v1beta/openai/", null));
        assertThat(same.chat().baseUrl())
                .isEqualTo("https://proxy.example/v1beta/openai/");
        assertThat(same.embedding().baseUrl())
                .isEqualTo("https://proxy.example/v1beta/openai/");

        LlmSettings different = resolve(llm("groq", "gemini", "k", "k2", null, null,
                "https://groq-proxy.example/v1", null),
                Map.of());
        assertThat(different.chat().baseUrl())
                .isEqualTo("https://groq-proxy.example/v1");
        assertThat(different.embedding().baseUrl())
                .isEqualTo("https://generativelanguage.googleapis.com/v1beta/openai/");
    }

    @Test
    @DisplayName("embedding-base-url override wins over base-url for the embedding side")
    void embeddingBaseUrlOverride_wins() {
        LlmSettings settings = resolve(llm("openai", null, "k", null, null, null,
                "https://chat.example/v1", "https://embed.example/v1"));

        assertThat(settings.chat().baseUrl()).isEqualTo("https://chat.example/v1");
        assertThat(settings.embedding().baseUrl()).isEqualTo("https://embed.example/v1");
    }

    @Test
    @DisplayName("model overrides are per-side and do not leak across providers")
    void modelOverrides_perSide() {
        LlmSettings settings = resolve(llm("groq", "ollama", "k", null,
                "custom-chat", "custom-embed", null, null));

        assertThat(settings.chat().model()).isEqualTo("custom-chat");
        assertThat(settings.embedding().model()).isEqualTo("custom-embed");
        assertThat(settings.embedding().provider()).isEqualTo("ollama");
    }

    @Test
    @DisplayName("unknown embedding provider keeps chat usable and names valid choices")
    void unknownEmbeddingProvider_problem() {
        LlmSettings settings = resolve(
                llm("ollama", "banana", null, null, null, null, null, null));

        assertThat(settings.chat().usable()).isTrue();
        assertThat(settings.embedding().usable()).isFalse();
        assertThat(settings.embedding().problem()).contains("banana");
    }
}
