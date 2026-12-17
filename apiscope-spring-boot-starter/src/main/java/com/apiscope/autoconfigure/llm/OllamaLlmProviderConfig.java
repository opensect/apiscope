package com.apiscope.autoconfigure.llm;

import com.apiscope.autoconfigure.ApiScopeAutoConfiguration;
import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.infrastructure.LlmAdapter;
import com.apiscope.core.llm.ApiscopeChatProvider;
import com.apiscope.core.llm.ApiscopeChatProviderCondition;
import com.apiscope.core.llm.ApiscopeEmbeddingModel;
import com.apiscope.core.llm.ApiscopeEmbeddingProvider;
import com.apiscope.core.llm.ApiscopeEmbeddingProviderCondition;
import com.apiscope.core.llm.LlmClientFactory;
import com.apiscope.core.llm.LlmProviderDefinition;
import com.apiscope.core.llm.usage.LlmUsageRecorder;
import org.springframework.ai.embedding.EmbeddingModel;
import com.apiscope.core.llm.LlmSettings;
import com.apiscope.core.port.LlmPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.OllamaEmbeddingModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaOptions;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.env.Environment;

/**
 * Ollama provider (local, no API key): activated by
 * {@code apiscope.llm.provider=ollama} for chat and/or
 * {@code apiscope.llm.embedding-provider=ollama} for embeddings — including
 * the default Groq-chat → Ollama-embedding pairing.
 *
 * <p>Defaults: chat model {@code llama3.2}, embedding model
 * {@code nomic-embed-text}, base URL {@code http://localhost:11434}
 * (override via {@code apiscope.llm.chat-model} / {@code embedding-model} /
 * {@code base-url} / {@code embedding-base-url}). Models are never pulled
 * automatically (Spring AI's default pull strategy is NEVER); pull them
 * yourself with {@code ollama pull <model>}.</p>
 *
 * <p>Requires {@code spring-ai-starter-model-ollama} (or
 * {@code spring-ai-ollama}) on the host app's classpath; without it this
 * configuration backs off and the status endpoint reports the side as not
 * configured. Chat is exposed only as APIScope's {@link LlmPort} and
 * embedding only as an {@link ApiscopeEmbeddingModel} holder — host
 * {@code ChatModel}/{@code EmbeddingModel} wiring is never hijacked.</p>
 */
@AutoConfiguration
@AutoConfigureBefore(ApiScopeAutoConfiguration.class)
@ConditionalOnClass(name = "org.springframework.ai.ollama.OllamaChatModel")
@ConditionalOnProperty(prefix = "apiscope", name = "enabled",
        havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(ApiScopeProperties.class)
public class OllamaLlmProviderConfig {

    private static final Logger log = LoggerFactory.getLogger(OllamaLlmProviderConfig.class);

    @Bean
    @Conditional(ApiscopeChatProviderCondition.class)
    @ApiscopeChatProvider("ollama")
    @ConditionalOnMissingBean(LlmPort.class)
    public LlmPort apiscopeOllamaLlmPort(ApiScopeProperties properties,
                                         Environment environment,
                                         ObjectProvider<LlmUsageRecorder> usageRecorder) {
        LlmSettings.Side side = LlmSettings.resolve(properties.llm(), LlmSettings.envLookup(environment)).chat();
        log.info("[APIScope] LLM chat provider: ollama, model '{}', base URL {}",
                LogSanitizer.model(side.model()),
                LogSanitizer.baseUrl(side.baseUrl()));
        OllamaChatModel chatModel = OllamaChatModel.builder()
                .ollamaApi(ollamaApi(side, environment))
                .defaultOptions(OllamaOptions.builder().model(side.model()).build())
                .build();
        return new LlmAdapter(chatModel, usageRecorder.getIfAvailable(),
                side.provider(), side.model());
    }

    @Bean
    @Conditional(ApiscopeEmbeddingProviderCondition.class)
    @ApiscopeEmbeddingProvider("ollama")
    @ConditionalOnMissingBean(ApiscopeEmbeddingModel.class)
    public ApiscopeEmbeddingModel apiscopeOllamaEmbeddingModel(
            ApiScopeProperties properties, Environment environment) {
        LlmSettings.Side side = LlmSettings.resolve(properties.llm(), LlmSettings.envLookup(environment)).embedding();
        log.info("[APIScope] Embedding provider: ollama, model '{}', base URL {}",
                LogSanitizer.model(side.model()),
                LogSanitizer.baseUrl(side.baseUrl()));
        OllamaEmbeddingModel embeddingModel = OllamaEmbeddingModel.builder()
                .ollamaApi(ollamaApi(side, environment))
                .defaultOptions(OllamaOptions.builder().model(side.model()).build())
                .build();
        return new ApiscopeEmbeddingModel(embeddingModel);
    }

    /**
     * Runtime-configuration factory: builds Ollama clients for the LLM
     * settings UI whenever the Ollama client library is present,
     * independent of the startup provider selection.
     */
    @Bean
    public LlmClientFactory apiscopeOllamaClientFactory(Environment environment) {
        return new LlmClientFactory() {
            @Override
            public String provider() {
                return "ollama";
            }

            @Override
            public LlmPort createChat(LlmSettings.Side side,
                                      LlmUsageRecorder usageRecorder) {
                OllamaChatModel chatModel = OllamaChatModel.builder()
                        .ollamaApi(ollamaApi(side, environment))
                        .defaultOptions(OllamaOptions.builder()
                                .model(side.model()).build())
                        .build();
                return new LlmAdapter(chatModel, usageRecorder,
                        side.provider(), side.model());
            }

            @Override
            public EmbeddingModel createEmbedding(LlmSettings.Side side) {
                return OllamaEmbeddingModel.builder()
                        .ollamaApi(ollamaApi(side, environment))
                        .defaultOptions(OllamaOptions.builder()
                                .model(side.model()).build())
                        .build();
            }
        };
    }

    private static OllamaApi ollamaApi(LlmSettings.Side side,
                                       Environment environment) {
        OllamaApi.Builder builder = OllamaApi.builder()
                .baseUrl(side.baseUrl())
                .restClientBuilder(LlmHttpClients.restClientBuilder(environment));
        if (LlmHttpClients.webClientPresent()) {
            builder.webClientBuilder(
                    LlmHttpClients.webClientBuilder(environment));
        }
        return builder.build();
    }

    /** Provider definition discovered via ServiceLoader; see LlmProviderDefinition. */
    public static final class Definition implements LlmProviderDefinition {
        @Override public String provider() { return "ollama"; }
        @Override public String defaultChatModel() { return "llama3.2"; }
        @Override public String defaultEmbeddingModel() { return "nomic-embed-text"; }
        @Override public String defaultBaseUrl() { return "http://localhost:11434"; }
        @Override public String apiKeyEnvVar() { return null; }
        @Override public String dependency() { return "spring-ai-starter-model-ollama (or spring-ai-ollama)"; }
    }
}
