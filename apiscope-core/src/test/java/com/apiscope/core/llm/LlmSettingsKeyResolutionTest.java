package com.apiscope.core.llm;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static com.apiscope.core.llm.TestProviderDefinitions.llm;
import static com.apiscope.core.llm.TestProviderDefinitions.resolve;
import static org.assertj.core.api.Assertions.assertThat;

/** Provider selection: API-key fallback chains and graceful problems. */
class LlmSettingsKeyResolutionTest {

    @Test
    @DisplayName("embedding-provider=groq is a problem, not a silent redirect")
    void groqEmbedding_isProblem() {
        LlmSettings settings = resolve(
                llm("groq", "groq", "test-key", null, null, null, null, null));

        assertThat(settings.embedding().provider()).isEqualTo("groq");
        assertThat(settings.embedding().model()).isNull();
        assertThat(settings.embedding().usable()).isFalse();
        assertThat(settings.embedding().problem()).contains("no embeddings API");
        assertThat(settings.chat().usable()).isTrue();
    }

    @Test
    @DisplayName("missing cloud key is a problem naming the env var, model still reported")
    void missingKey_isProblemNamingEnvVar() {
        LlmSettings settings = resolve(
                llm("gemini", null, null, null, null, null, null, null));

        assertThat(settings.chat().usable()).isFalse();
        assertThat(settings.chat().apiKeyRequired()).isTrue();
        assertThat(settings.chat().apiKeyConfigured()).isFalse();
        assertThat(settings.chat().model()).isEqualTo("gemini-4-hydrogen");
        assertThat(settings.chat().problem()).contains("GEMINI_API_KEY");
        assertThat(settings.embedding().problem()).contains("GEMINI_API_KEY");
    }

    @Test
    @DisplayName("embedding key falls back to chat api-key only for the same provider")
    void embeddingKeyFallback_sameProviderOnly() {
        LlmSettings same = resolve(
                llm("openai", null, "openai-key", null, null, null, null, null));
        assertThat(same.embedding().apiKeyConfigured()).isTrue();

        LlmSettings different = resolve(
                llm("groq", "openai", "groq-key", null, null, null, null, null));
        assertThat(different.embedding().apiKeyConfigured()).isFalse();
        assertThat(different.embedding().problem()).contains("OPENAI_API_KEY");
    }

    @Test
    @DisplayName("invalid provider degrades to host sides with a problem, no exception")
    void invalidProvider_degradesWithProblem() {
        LlmSettings settings = resolve(
                llm("banana", null, null, null, null, null, null, null));

        assertThat(settings.chatSelected()).isTrue();
        assertThat(settings.chat().provider()).isEqualTo("host");
        assertThat(settings.chat().model()).isNull();
        assertThat(settings.chat().usable()).isFalse();
        assertThat(settings.chat().problem()).contains("banana");
        assertThat(settings.embedding().problem()).contains("banana");
    }

    @Test
    @DisplayName("invalid embedding-provider leaves chat usable")
    void invalidEmbeddingProvider_chatStillUsable() {
        LlmSettings settings = resolve(
                llm("ollama", "banana", null, null, null, null, null, null));

        assertThat(settings.chat().provider()).isEqualTo("ollama");
        assertThat(settings.chat().usable()).isTrue();
        assertThat(settings.embedding().provider()).isEqualTo("host");
        assertThat(settings.embedding().problem()).contains("embedding-provider");
    }

    @Test
    @DisplayName("side toString never contains the API key")
    void sideToString_masksKey() {
        LlmSettings settings = resolve(
                llm("groq", null, "super-secret-value", null, null, null, null, null));
        assertThat(settings.chat().toString()).doesNotContain("super-secret-value");
        assertThat(settings.toString()).doesNotContain("super-secret-value");
    }

    @org.junit.jupiter.api.Test
    void sideToStringStripsUrlUserinfo() {
        var side = new LlmSettings.Side("gemini", "model",
                "https://user:pass@example.com/v1", "secret-key",
                true, true, "GEMINI_API_KEY", "dep", null);

        org.assertj.core.api.Assertions.assertThat(side.toString())
                .doesNotContain("user:pass", "secret-key")
                .contains("***@example.com");
    }

}
