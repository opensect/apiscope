package com.apiscope.core.llm;

import com.apiscope.core.config.ApiScopeProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static com.apiscope.core.llm.TestProviderDefinitions.llm;
import static com.apiscope.core.llm.TestProviderDefinitions.resolve;
import static org.assertj.core.api.Assertions.assertThat;

/** Provider selection: defaults and the chat/embedding pairing rule. */
class LlmSettingsPairingTest {

    @Test
    @DisplayName("unset provider resolves both sides to host (original behaviour)")
    void unsetProvider_resolvesToHost() {
        LlmSettings settings = resolve(ApiScopeProperties.Llm.none());

        assertThat(settings.chatSelected()).isFalse();
        assertThat(settings.embeddingSelected()).isFalse();
        assertThat(settings.chat().provider()).isEqualTo("host");
        assertThat(settings.embedding().provider()).isEqualTo("host");
        assertThat(settings.chat().model()).isNull();
        assertThat(settings.chat().problem()).isNull();
        assertThat(settings.chat().usable()).isFalse();
    }

    @Test
    @DisplayName("groq chat pairs with ollama embeddings by default")
    void groqChat_pairsWithOllamaEmbeddingByDefault() {
        LlmSettings settings = resolve(
                llm("groq", null, "test-key", null, null, null, null, null));

        assertThat(settings.chat().provider()).isEqualTo("groq");
        assertThat(settings.chat().model()).isEqualTo("llama-3.3-70b-versatile");
        assertThat(settings.chat().baseUrl()).isEqualTo("https://api.groq.com/openai/v1");
        assertThat(settings.chat().apiKeyRequired()).isTrue();
        assertThat(settings.chat().apiKeyConfigured()).isTrue();
        assertThat(settings.chat().usable()).isTrue();
        assertThat(settings.embedding().provider()).isEqualTo("ollama");
        assertThat(settings.embedding().model()).isEqualTo("nomic-embed-text");
        assertThat(settings.embedding().baseUrl()).isEqualTo("http://localhost:11434");
        assertThat(settings.embedding().apiKeyRequired()).isFalse();
        assertThat(settings.embedding().usable()).isTrue();
    }

    @Test
    @DisplayName("explicit embedding-provider overrides the groq pairing")
    void groqChat_explicitEmbeddingProviderOverridesPairing() {
        LlmSettings settings = resolve(
                llm("groq", "gemini", "groq-key", null, null, null, null, null),
                Map.of("GEMINI_API_KEY", "gemini-key"));

        assertThat(settings.embedding().provider()).isEqualTo("gemini");
        assertThat(settings.embedding().model()).isEqualTo("gemini-embedding-001");
        assertThat(settings.embedding().apiKeyConfigured()).isTrue();
        assertThat(settings.embedding().usable()).isTrue();
    }

    @Test
    @DisplayName("gemini defaults and env-var key fallback")
    void gemini_defaultsAndEnvKey() {
        LlmSettings settings = resolve(
                llm("gemini", null, null, null, null, null, null, null),
                Map.of("GEMINI_API_KEY", "env-key"));

        assertThat(settings.chat().model()).isEqualTo("gemini-4-hydrogen");
        assertThat(settings.chat().baseUrl())
                .isEqualTo("https://generativelanguage.googleapis.com/v1beta/openai/");
        assertThat(settings.chat().apiKeyConfigured()).isTrue();
        assertThat(settings.embedding().provider()).isEqualTo("gemini");
        assertThat(settings.embedding().model()).isEqualTo("gemini-embedding-001");
        assertThat(settings.embedding().apiKeyConfigured()).isTrue();
        assertThat(settings.embedding().usable()).isTrue();
    }

    @Test
    @DisplayName("ollama defaults need no key; explicit models/base URLs win")
    void ollama_defaultsAndOverrides() {
        LlmSettings defaults = resolve(
                llm("ollama", null, null, null, null, null, null, null));
        assertThat(defaults.chat().model()).isEqualTo("llama3.2");
        assertThat(defaults.embedding().model()).isEqualTo("nomic-embed-text");
        assertThat(defaults.chat().apiKeyRequired()).isFalse();
        assertThat(defaults.chat().apiKeyConfigured()).isFalse();
        assertThat(defaults.chat().usable()).isTrue();

        LlmSettings custom = resolve(
                llm("ollama", null, null, null, "qwen2.5", "mxbai-embed-large",
                        "http://ollama.internal:11434", null));
        assertThat(custom.chat().model()).isEqualTo("qwen2.5");
        assertThat(custom.embedding().model()).isEqualTo("mxbai-embed-large");
        // Same provider: embedding base URL falls back to base-url.
        assertThat(custom.embedding().baseUrl()).isEqualTo("http://ollama.internal:11434");
    }

    @Test
    @DisplayName("embedding-provider alone selects embedding while chat stays host")
    void embeddingProviderAlone_chatStaysHost() {
        LlmSettings settings = resolve(
                llm(null, "gemini", null, "emb-key", null, null, null, null));

        assertThat(settings.chatSelected()).isFalse();
        assertThat(settings.chat().provider()).isEqualTo("host");
        assertThat(settings.embeddingSelected()).isTrue();
        assertThat(settings.embedding().provider()).isEqualTo("gemini");
        assertThat(settings.embedding().usable()).isTrue();
    }

    @Test
    @DisplayName("provider names are case-insensitive and blanks mean unset")
    void providerNormalisation() {
        LlmSettings settings = resolve(
                llm(" Groq ", "  ", "test-key", null, null, null, null, null));
        assertThat(settings.chat().provider()).isEqualTo("groq");
        assertThat(settings.embedding().provider()).isEqualTo("ollama");
    }
}
