package com.apiscope.core.llm;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.llm.usage.LlmUsageRecorder;
import com.apiscope.core.port.LlmPort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Runtime LLM configuration: apply/clear/override precedence, validation
 * that changes nothing on failure, key fallback rules, and key secrecy.
 * Factories are fakes capturing the resolved side; no network.
 */
class RuntimeLlmConfigTest {

    private static ApiScopeProperties properties(ApiScopeProperties.Llm llm) {
        return new ApiScopeProperties(true, 5, null, "./store.json",
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of()), null, llm);
    }

    private static LlmPort fakePort(String reply) {
        return new LlmPort() {
            @Override
            public String complete(String system, String context, String question) {
                return reply;
            }

            @Override
            public Flux<String> stream(String system, String context, String question) {
                return Flux.just(reply);
            }
        };
    }

    private static EmbeddingModel fakeEmbedding() {
        return new EmbeddingModel() {
            @Override
            public EmbeddingResponse call(EmbeddingRequest request) {
                return new EmbeddingResponse(List.of());
            }

            @Override
            public float[] embed(Document document) {
                return new float[]{0.1f};
            }
        };
    }

    private static LlmClientFactory factory(String provider,
                                            AtomicReference<LlmSettings.Side> captured) {
        return new LlmClientFactory() {
            @Override
            public String provider() {
                return provider;
            }

            @Override
            public LlmPort createChat(LlmSettings.Side side, LlmUsageRecorder recorder) {
                captured.set(side);
                return fakePort(provider + "-reply");
            }

            @Override
            public EmbeddingModel createEmbedding(LlmSettings.Side side) {
                captured.set(side);
                return fakeEmbedding();
            }
        };
    }

    private static RuntimeLlmConfig config(ApiScopeProperties.Llm llm,
                                           Map<String, String> env,
                                           List<LlmClientFactory> factories) {
        ApiScopeProperties props = properties(llm);
        return new RuntimeLlmConfig(props, env::get,
                TestProviderDefinitions.all(), factories,
                new LlmUsageRecorder(props));
    }

    @Test
    @DisplayName("apply chat overrides properties; clear reverts; key never in view")
    void applyChat_overridesAndClearReverts() {
        AtomicReference<LlmSettings.Side> captured = new AtomicReference<>();
        RuntimeLlmConfig config = config(
                TestProviderDefinitions.llm("ollama", null, null, null,
                        null, null, null, null),
                Map.of(),
                List.of(factory("gemini", captured), factory("ollama", captured)));

        RuntimeLlmConfig.SideView applied =
                config.applyChat("gemini", "gemini-custom", "secret-key-123");

        assertThat(applied.provider()).isEqualTo("gemini");
        assertThat(applied.model()).isEqualTo("gemini-custom");
        assertThat(applied.source()).isEqualTo("runtime");
        assertThat(applied.apiKeyConfigured()).isTrue();
        assertThat(applied.toString()).doesNotContain("secret-key-123");
        assertThat(captured.get().apiKey()).isEqualTo("secret-key-123");
        assertThat(captured.get().toString()).doesNotContain("secret-key-123");
        assertThat(config.chatDelegate()).isNotNull();
        assertThat(config.view(false).chat().provider()).isEqualTo("gemini");
        assertThat(config.view(false).toString()).doesNotContain("secret-key-123");
        assertThat(config.effectiveInfo().chat().provider()).isEqualTo("gemini");

        RuntimeLlmConfig.SideView cleared = config.clearChat(true);
        assertThat(cleared.provider()).isEqualTo("ollama");
        assertThat(cleared.source()).isEqualTo("properties");
        assertThat(config.chatDelegate()).isNull();
    }

    @Test
    @DisplayName("blank model uses provider default; blank key falls back to env var")
    void blankModelAndKey_useDefaultsAndEnv() {
        AtomicReference<LlmSettings.Side> captured = new AtomicReference<>();
        RuntimeLlmConfig config = config(ApiScopeProperties.Llm.none(),
                Map.of("GEMINI_API_KEY", "env-key"),
                List.of(factory("gemini", captured)));

        RuntimeLlmConfig.SideView applied = config.applyChat("gemini", " ", null);

        assertThat(applied.model()).isEqualTo("gemini-4-hydrogen");
        assertThat(captured.get().apiKey()).isEqualTo("env-key");
    }

    @Test
    @DisplayName("property key is reused only for the same provider")
    void propertyKey_notReusedAcrossProviders() {
        AtomicReference<LlmSettings.Side> captured = new AtomicReference<>();
        RuntimeLlmConfig config = config(
                TestProviderDefinitions.llm("openai", null, "openai-prop-key",
                        null, null, null, null, null),
                Map.of(),
                List.of(factory("gemini", captured), factory("openai", captured)));

        // Same provider: blank key keeps the property key.
        config.applyChat("openai", null, null);
        assertThat(captured.get().apiKey()).isEqualTo("openai-prop-key");

        // Different provider: the OpenAI property key must not be reused.
        assertThatThrownBy(() -> config.applyChat("gemini", null, null))
                .isInstanceOf(RuntimeLlmConfig.LlmConfigException.class)
                .hasMessageContaining("API key is required for 'gemini'")
                .hasMessageNotContaining("openai-prop-key");
        // Failed apply changed nothing: openai override still active.
        assertThat(config.view(false).chat().provider()).isEqualTo("openai");
    }

    @Test
    @DisplayName("unknown provider and missing key change nothing")
    void invalidInput_changesNothing() {
        RuntimeLlmConfig config = config(ApiScopeProperties.Llm.none(), Map.of(),
                List.of(factory("gemini", new AtomicReference<>())));

        assertThatThrownBy(() -> config.applyChat("nope", null, "k"))
                .isInstanceOf(RuntimeLlmConfig.LlmConfigException.class)
                .hasMessageContaining("Unknown LLM provider 'nope'");
        assertThatThrownBy(() -> config.applyChat("gemini", null, null))
                .isInstanceOf(RuntimeLlmConfig.LlmConfigException.class)
                .hasMessageContaining("GEMINI_API_KEY");
        assertThat(config.chatDelegate()).isNull();
        assertThat(config.view(false).chat().provider()).isEqualTo("host");
    }

    @Test
    @DisplayName("provider without client library on classpath is a plain error")
    void missingFactory_plainError() {
        RuntimeLlmConfig config = config(ApiScopeProperties.Llm.none(), Map.of(),
                List.of());

        assertThatThrownBy(() -> config.applyChat("gemini", null, "key"))
                .isInstanceOf(RuntimeLlmConfig.LlmConfigException.class)
                .hasMessageContaining("spring-ai-openai")
                .hasMessageContaining("not on the classpath");
        assertThat(config.view(false).providers())
                .filteredOn(p -> p.provider().equals("gemini"))
                .singleElement()
                .satisfies(p -> assertThat(p.clientAvailable()).isFalse());
    }

    @Test
    @DisplayName("embedding apply needs owned store; identity follows the override")
    void applyEmbedding_ownedStoreAndIdentity() {
        AtomicReference<LlmSettings.Side> captured = new AtomicReference<>();
        RuntimeLlmConfig config = config(ApiScopeProperties.Llm.none(), Map.of(),
                List.of(factory("gemini", captured)));

        // Host-owned store (never registered): refused, nothing changes.
        assertThatThrownBy(() -> config.applyEmbedding("gemini", null, "key"))
                .isInstanceOf(RuntimeLlmConfig.LlmConfigException.class)
                .hasMessageContaining("own vector store");
        assertThat(config.embeddingConfigured()).isFalse();

        config.registerOwnedEmbeddingStore(null);
        RuntimeLlmConfig.SideView applied =
                config.applyEmbedding("gemini", null, "key");
        assertThat(applied.model()).isEqualTo("gemini-embedding-001");
        assertThat(config.embeddingConfigured()).isTrue();
        assertThat(config.embeddingIdentity())
                .isEqualTo("gemini|gemini-embedding-001");
        assertThat(config.delegatingEmbeddingModel().hasDelegate()).isTrue();

        config.clearEmbedding();
        assertThat(config.embeddingConfigured()).isFalse();
        assertThat(config.embeddingIdentity()).isEqualTo("host|unknown");
    }

    @Test
    @DisplayName("groq embeddings are refused with the capable alternatives named")
    void groqEmbedding_refused() {
        RuntimeLlmConfig config = config(ApiScopeProperties.Llm.none(), Map.of(),
                List.of(factory("groq", new AtomicReference<>())));
        config.registerOwnedEmbeddingStore(null);

        assertThatThrownBy(() -> config.applyEmbedding("groq", null, "key"))
                .isInstanceOf(RuntimeLlmConfig.LlmConfigException.class)
                .hasMessageContaining("no embeddings API")
                .hasMessageContaining("gemini");
    }

    @Test
    @DisplayName("chat change never rebuilds the embedding side")
    void chatChange_leavesEmbeddingAlone() {
        RuntimeLlmConfig config = config(
                TestProviderDefinitions.llm("ollama", null, null, null,
                        null, null, null, null),
                Map.of(),
                List.of(factory("groq", new AtomicReference<>()),
                        factory("ollama", new AtomicReference<>())));
        config.registerOwnedEmbeddingStore(fakeEmbedding());

        config.applyChat("groq", null, "groq-key");

        // Embedding stays the property-based ollama side, not re-paired.
        assertThat(config.view(false).embedding().provider()).isEqualTo("ollama");
        assertThat(config.view(false).embedding().source()).isEqualTo("properties");
        assertThat(config.embeddingIdentity()).isEqualTo("ollama|nomic-embed-text");
    }

    @Test
    @DisplayName("runtime config disabled by property refuses apply and clear")
    void disabled_refuses() {
        ApiScopeProperties.Llm llm = new ApiScopeProperties.Llm(
                null, null, null, null, null, null, null, null,
                10, 100, false, 100);
        RuntimeLlmConfig config = config(llm, Map.of(),
                List.of(factory("ollama", new AtomicReference<>())));

        assertThat(config.view(false).runtimeConfigEnabled()).isFalse();
        assertThatThrownBy(() -> config.applyChat("ollama", null, null))
                .isInstanceOf(RuntimeLlmConfig.LlmConfigException.class)
                .hasMessageContaining("runtime-config-enabled=false");
        assertThatThrownBy(() -> config.clearChat(false))
                .isInstanceOf(RuntimeLlmConfig.LlmConfigException.class);
    }

    @Test
    @DisplayName("model-listing key comes from the runtime override for that provider")
    void apiKeyForModelListing_runtimeOverride() {
        RuntimeLlmConfig config = config(ApiScopeProperties.Llm.none(), Map.of(),
                List.of(factory("gemini", new AtomicReference<>())));
        config.applyChat("gemini", null, "runtime-key");

        assertThat(config.apiKeyForModelListing("gemini")).isEqualTo("runtime-key");
        assertThat(config.apiKeyForModelListing("openai")).isNull();
        assertThat(config.effectiveChatProvider()).isEqualTo("gemini");
        assertThat(config.configuredChatModel("gemini"))
                .isEqualTo("gemini-4-hydrogen");
    }
}
