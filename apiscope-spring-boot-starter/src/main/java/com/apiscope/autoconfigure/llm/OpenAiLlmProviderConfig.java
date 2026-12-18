package com.apiscope.autoconfigure.llm;

import com.apiscope.autoconfigure.ApiScopeAutoConfiguration;
import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.llm.ApiscopeChatProvider;
import com.apiscope.core.llm.ApiscopeChatProviderCondition;
import com.apiscope.core.llm.ApiscopeEmbeddingModel;
import com.apiscope.core.llm.ApiscopeEmbeddingProvider;
import com.apiscope.core.llm.ApiscopeEmbeddingProviderCondition;
import com.apiscope.core.llm.LlmProviderDefinition;
import com.apiscope.core.llm.LlmClientFactory;
import com.apiscope.core.llm.usage.LlmUsageRecorder;
import org.springframework.ai.embedding.EmbeddingModel;
import com.apiscope.core.llm.LlmSettings;
import com.apiscope.core.port.LlmPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
 * OpenAI provider: activated by {@code apiscope.llm.provider=openai} for
 * chat and/or {@code apiscope.llm.embedding-provider=openai} for embeddings.
 *
 * <p>API key from {@code apiscope.llm.api-key} or the
 * {@code OPENAI_API_KEY} environment variable (embedding key:
 * {@code apiscope.llm.embedding-api-key}, then {@code OPENAI_API_KEY}, then
 * the chat key when both sides are OpenAI). Defaults: chat model
 * {@code gpt-4o-mini}, embedding model {@code text-embedding-3-small},
 * base URL {@code https://api.openai.com/v1}. A missing key registers no
 * beans for that side — the host app starts, Explorer works, and the status
 * endpoint reports the side as not configured. Keys are never logged.</p>
 *
 * <p>Requires {@code spring-ai-openai} on the host app's classpath.
 * Chat/embedding models are exposed only as APIScope's {@link LlmPort} /
 * {@link ApiscopeEmbeddingModel}, never as host-visible model beans.</p>
 */
@AutoConfiguration
@AutoConfigureBefore(ApiScopeAutoConfiguration.class)
@ConditionalOnClass(name = "org.springframework.ai.openai.OpenAiChatModel")
@ConditionalOnProperty(prefix = "apiscope", name = "enabled",
        havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(ApiScopeProperties.class)
public class OpenAiLlmProviderConfig {

    private static final Logger log = LoggerFactory.getLogger(OpenAiLlmProviderConfig.class);

    @Bean
    @Conditional(ApiscopeChatProviderCondition.class)
    @ApiscopeChatProvider("openai")
    @ConditionalOnMissingBean(LlmPort.class)
    public LlmPort apiscopeOpenAiLlmPort(ApiScopeProperties properties,
                                         Environment environment, ObjectProvider<LlmUsageRecorder> usageRecorder) {
        LlmSettings.Side side = LlmSettings.resolve(properties.llm(), LlmSettings.envLookup(environment)).chat();
        log.info("[APIScope] LLM chat provider: openai, model \'{}\'", LogSanitizer.model(side.model()));
        return OpenAiCompatibleModels.chatLlmPort(side, environment, usageRecorder.getIfAvailable());
    }

    @Bean
    @Conditional(ApiscopeEmbeddingProviderCondition.class)
    @ApiscopeEmbeddingProvider("openai")
    @ConditionalOnMissingBean(ApiscopeEmbeddingModel.class)
    public ApiscopeEmbeddingModel apiscopeOpenAiEmbeddingModel(
            ApiScopeProperties properties, Environment environment) {
        LlmSettings.Side side = LlmSettings.resolve(properties.llm(), LlmSettings.envLookup(environment)).embedding();
        log.info("[APIScope] Embedding provider: openai, model \'{}\'", LogSanitizer.model(side.model()));
        return OpenAiCompatibleModels.embeddingModel(side, environment);
    }


    /**
     * Runtime-configuration factory: builds openai clients for the
     * LLM settings UI whenever the OpenAI client library is present,
     * independent of the startup provider selection.
     */
    @Bean
    public LlmClientFactory apiscopeOpenaiClientFactory(
            Environment environment) {
        return new LlmClientFactory() {
            @Override
            public String provider() {
                return "openai";
            }

            @Override
            public LlmPort createChat(LlmSettings.Side side,
                                      LlmUsageRecorder usageRecorder) {
                return OpenAiCompatibleModels.chatLlmPort(
                        side, environment, usageRecorder);
            }

            @Override
            public EmbeddingModel createEmbedding(LlmSettings.Side side) {
                return OpenAiCompatibleModels.rawEmbeddingModel(side, environment);
            }
        };
    }

    /** Provider definition discovered via ServiceLoader; see LlmProviderDefinition. */
    public static final class Definition implements LlmProviderDefinition {
        @Override public String provider() { return "openai"; }
        @Override public String defaultChatModel() { return "gpt-4o-mini"; }
        @Override public String defaultEmbeddingModel() { return "text-embedding-3-small"; }
        @Override public String defaultBaseUrl() { return "https://api.openai.com/v1"; }
        @Override public String apiKeyEnvVar() { return "OPENAI_API_KEY"; }
        @Override public String dependency() { return "spring-ai-openai"; }
    }
}
