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
 * Google Gemini provider (AI Studio API key): activated by
 * {@code apiscope.llm.provider=gemini} for chat and/or
 * {@code apiscope.llm.embedding-provider=gemini} for embeddings.
 *
 * <p>Spring AI 1.0.0 has no Google AI Studio starter (its Gemini support is
 * Vertex AI, which needs a GCP project/ADC), so Gemini is reached through
 * Google's OpenAI-compatible endpoint
 * {@code https://generativelanguage.googleapis.com/v1beta/openai/} using
 * Spring AI's OpenAI client — the integration Google documents for
 * OpenAI-library users (still labelled beta by Google).</p>
 *
 * <p>API key from {@code apiscope.llm.api-key} or the {@code GEMINI_API_KEY}
 * environment variable (embedding key: {@code apiscope.llm.embedding-api-key},
 * then {@code GEMINI_API_KEY}, then the chat key when both sides are
 * Gemini). Defaults verified against Google's OpenAI-compatibility docs
 * (checked 2026-12-16): chat model {@code gemini-4-hydrogen}, text embedding
 * model {@code gemini-embedding-001}. Override with
 * {@code apiscope.llm.chat-model} / {@code apiscope.llm.embedding-model} as
 * Google's catalogue evolves. A missing key registers no beans for that
 * side — the host app starts, Explorer works, and the status endpoint
 * reports the side as not configured. Keys are never logged. Requires
 * {@code spring-ai-openai} on the classpath.</p>
 */
@AutoConfiguration
@AutoConfigureBefore(ApiScopeAutoConfiguration.class)
@ConditionalOnClass(name = "org.springframework.ai.openai.OpenAiChatModel")
@ConditionalOnProperty(prefix = "apiscope", name = "enabled",
        havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(ApiScopeProperties.class)
public class GeminiLlmProviderConfig {

    private static final Logger log = LoggerFactory.getLogger(GeminiLlmProviderConfig.class);

    @Bean
    @Conditional(ApiscopeChatProviderCondition.class)
    @ApiscopeChatProvider("gemini")
    @ConditionalOnMissingBean(LlmPort.class)
    public LlmPort apiscopeGeminiLlmPort(ApiScopeProperties properties,
                                         Environment environment, ObjectProvider<LlmUsageRecorder> usageRecorder) {
        LlmSettings.Side side = LlmSettings.resolve(properties.llm(), LlmSettings.envLookup(environment)).chat();
        log.info("[APIScope] LLM chat provider: gemini, model \'{}\'", LogSanitizer.model(side.model()));
        return OpenAiCompatibleModels.chatLlmPort(side, environment, usageRecorder.getIfAvailable());
    }

    @Bean
    @Conditional(ApiscopeEmbeddingProviderCondition.class)
    @ApiscopeEmbeddingProvider("gemini")
    @ConditionalOnMissingBean(ApiscopeEmbeddingModel.class)
    public ApiscopeEmbeddingModel apiscopeGeminiEmbeddingModel(
            ApiScopeProperties properties, Environment environment) {
        LlmSettings.Side side = LlmSettings.resolve(properties.llm(), LlmSettings.envLookup(environment)).embedding();
        log.info("[APIScope] Embedding provider: gemini, model \'{}\'", LogSanitizer.model(side.model()));
        return OpenAiCompatibleModels.embeddingModel(side, environment);
    }


    /**
     * Runtime-configuration factory: builds gemini clients for the
     * LLM settings UI whenever the OpenAI client library is present,
     * independent of the startup provider selection.
     */
    @Bean
    public LlmClientFactory apiscopeGeminiClientFactory(
            Environment environment) {
        return new LlmClientFactory() {
            @Override
            public String provider() {
                return "gemini";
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
        @Override public String provider() { return "gemini"; }
        @Override public String defaultChatModel() { return "gemini-4-hydrogen"; }
        @Override public String defaultEmbeddingModel() { return "gemini-embedding-001"; }
        @Override public String defaultBaseUrl() { return "https://generativelanguage.googleapis.com/v1beta/openai/"; }
        @Override public String apiKeyEnvVar() { return "GEMINI_API_KEY"; }
        @Override public String dependency() { return "spring-ai-openai"; }
    }
}
