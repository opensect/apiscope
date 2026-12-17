package com.apiscope.autoconfigure.llm;

import com.apiscope.autoconfigure.ApiScopeAutoConfiguration;
import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.llm.LlmProviderInfo;
import com.apiscope.core.llm.LlmSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.util.ClassUtils;

/**
 * Registers the {@link LlmProviderInfo} bean the status endpoint reads, and
 * logs provider selection problems once at startup (invalid provider,
 * missing API key naming the env var to set, Groq embedding pairing, missing
 * provider dependency). Never logs key values and never fails startup:
 * every problem degrades to a not-configured side in the status endpoint
 * while the host app and API Explorer keep working.
 */
@AutoConfiguration
@AutoConfigureBefore(ApiScopeAutoConfiguration.class)
@ConditionalOnProperty(prefix = "apiscope", name = "enabled",
        havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(ApiScopeProperties.class)
public class LlmProviderInfoAutoConfiguration {

    private static final Logger log =
            LoggerFactory.getLogger(LlmProviderInfoAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean(LlmProviderInfo.class)
    public LlmProviderInfo llmProviderInfo(ApiScopeProperties properties,
                                           Environment environment) {
        LlmSettings settings = LlmSettings.resolve(properties.llm(), LlmSettings.envLookup(environment));
        if (settings.chatSelected() || settings.embeddingSelected()) {
            log.info("[APIScope] LLM providers: chat={} (model {}), embedding={} (model {})",
                    settings.chat().provider(),
                    LogSanitizer.model(settings.chat().model()),
                    settings.embedding().provider(),
                    LogSanitizer.model(settings.embedding().model()));
            if ("groq".equals(settings.chat().provider())
                    && properties.llm().embeddingProvider() == null) {
                log.warn("[APIScope] Groq has no embeddings API — pairing Groq chat with "
                        + "Ollama embeddings (model '{}'). Set "
                        + "apiscope.llm.embedding-provider=openai|gemini|ollama to change "
                        + "the pairing.", LogSanitizer.model(settings.embedding().model()));
            }
        }
        warnIfProblem(settings.chat());
        warnIfProblem(settings.embedding());
        warnIfDependencyMissing("chat", settings.chat());
        warnIfDependencyMissing("embedding", settings.embedding());
        return settings.toInfo();
    }

    private static void warnIfProblem(LlmSettings.Side settings) {
        if (settings.problem() != null) {
            log.warn("[APIScope] {} (API Explorer still works; check "
                    + "GET /apiscope/api/status)", settings.problem());
        }
    }

    private static void warnIfDependencyMissing(String side, LlmSettings.Side settings) {
        if (!settings.usable()) return;
        // Check the class for the side actually being configured:
        // an embedding side needs the embedding model class, not chat.
        boolean embedding = "embedding".equals(side);
        String className = "ollama".equals(settings.provider())
                ? "org.springframework.ai.ollama.Ollama"
                        + (embedding ? "EmbeddingModel" : "ChatModel")
                : "org.springframework.ai.openai.OpenAi"
                        + (embedding ? "EmbeddingModel" : "ChatModel");
        if (!ClassUtils.isPresent(className,
                LlmProviderInfoAutoConfiguration.class.getClassLoader())) {
            log.warn("[APIScope] LLM {} provider '{}' is selected but {} is not on the "
                            + "classpath — add the {} dependency. That side is not "
                            + "configured; API Explorer still works.",
                    side, settings.provider(), className, settings.dependency());
        }
    }
}
