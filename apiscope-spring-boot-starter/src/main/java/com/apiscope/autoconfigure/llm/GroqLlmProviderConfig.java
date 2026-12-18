package com.apiscope.autoconfigure.llm;

import com.apiscope.autoconfigure.ApiScopeAutoConfiguration;
import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.llm.ApiscopeChatProvider;
import com.apiscope.core.llm.ApiscopeChatProviderCondition;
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
 * Groq provider (chat only): activated by {@code apiscope.llm.provider=groq},
 * reached through Groq's OpenAI-compatible endpoint
 * {@code https://api.groq.com/openai/v1} using Spring AI's OpenAI client.
 *
 * <p><b>Groq has no embeddings API.</b> This file therefore has no embedding
 * bean: Groq chat pairs with Ollama embeddings by default, or with
 * OpenAI/Gemini embeddings via {@code apiscope.llm.embedding-provider}.
 * The pairing is shown in the status endpoint and logged at startup.</p>
 *
 * <p>API key from {@code apiscope.llm.api-key} or the {@code GROQ_API_KEY}
 * environment variable; default chat model {@code llama-3.3-70b-versatile}.
 * A missing key registers no chat bean — the host app starts, Explorer
 * works, and the status endpoint reports chat as not configured. Keys are
 * never logged. Requires {@code spring-ai-openai} on the classpath.</p>
 */
@AutoConfiguration
@AutoConfigureBefore(ApiScopeAutoConfiguration.class)
@ConditionalOnClass(name = "org.springframework.ai.openai.OpenAiChatModel")
@ConditionalOnProperty(prefix = "apiscope", name = "enabled",
        havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(ApiScopeProperties.class)
public class GroqLlmProviderConfig {

    private static final Logger log = LoggerFactory.getLogger(GroqLlmProviderConfig.class);

    @Bean
    @Conditional(ApiscopeChatProviderCondition.class)
    @ApiscopeChatProvider("groq")
    @ConditionalOnMissingBean(LlmPort.class)
    public LlmPort apiscopeGroqLlmPort(ApiScopeProperties properties,
                                       Environment environment, ObjectProvider<LlmUsageRecorder> usageRecorder) {
        LlmSettings.Side side = LlmSettings.resolve(properties.llm(), LlmSettings.envLookup(environment)).chat();
        log.info("[APIScope] LLM chat provider: groq, model \'{}\'", LogSanitizer.model(side.model()));
        return OpenAiCompatibleModels.chatLlmPort(side, environment, usageRecorder.getIfAvailable());
    }


    /**
     * Runtime-configuration factory: builds groq clients for the
     * LLM settings UI whenever the OpenAI client library is present,
     * independent of the startup provider selection.
     */
    @Bean
    public LlmClientFactory apiscopeGroqClientFactory(
            Environment environment) {
        return new LlmClientFactory() {
            @Override
            public String provider() {
                return "groq";
            }

            @Override
            public LlmPort createChat(LlmSettings.Side side,
                                      LlmUsageRecorder usageRecorder) {
                return OpenAiCompatibleModels.chatLlmPort(
                        side, environment, usageRecorder);
            }

            @Override
            public EmbeddingModel createEmbedding(LlmSettings.Side side) {
                throw new UnsupportedOperationException(
                        "'groq' has no embeddings API");
            }
        };
    }

    /** Provider definition discovered via ServiceLoader; see LlmProviderDefinition. */
    public static final class Definition implements LlmProviderDefinition {
        @Override public String provider() { return "groq"; }
        @Override public String defaultChatModel() { return "llama-3.3-70b-versatile"; }
        @Override public String defaultEmbeddingModel() { return null; }
        @Override public String defaultBaseUrl() { return "https://api.groq.com/openai/v1"; }
        @Override public String apiKeyEnvVar() { return "GROQ_API_KEY"; }
        @Override public String dependency() { return "spring-ai-openai"; }
    }
}
