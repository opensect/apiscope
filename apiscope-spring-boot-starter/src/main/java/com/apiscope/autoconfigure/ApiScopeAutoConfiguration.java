package com.apiscope.autoconfigure;

import com.apiscope.core.config.ApiScopeProperties;
import org.springframework.beans.factory.ObjectProvider;
import com.apiscope.core.config.VectorStoreConfig;
import com.apiscope.core.infrastructure.LlmAdapter;
import com.apiscope.core.llm.LlmChatNotSelectedCondition;
import com.apiscope.core.llm.usage.LlmUsageRecorder;
import com.apiscope.core.port.LlmPort;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;

/**
 * Ordered after Spring AI's model auto-configurations so that the
 * {@code @ConditionalOnBean} checks below (and in {@link VectorStoreConfig},
 * for {@code EmbeddingModel}) are evaluated only after the embedding / chat
 * beans they depend on have been registered. Without this, this
 * auto-configuration can sort before Spring AI's and the vector store /
 * LLM adapter beans are silently never created.
 *
 * <p>String names are used deliberately: the auto-configuration classes are
 * provider-specific (Ollama is the provider bundled with this starter) and
 * are not on this module's compile classpath. Names that are not present
 * at runtime are ignored by Spring Boot's auto-configuration sorting.
 */
@AutoConfiguration
@AutoConfigureAfter(name = {
        "org.springframework.ai.model.ollama.autoconfigure.OllamaEmbeddingAutoConfiguration",
        "org.springframework.ai.model.ollama.autoconfigure.OllamaChatAutoConfiguration",
        "org.springframework.ai.model.openai.autoconfigure.OpenAiEmbeddingAutoConfiguration",
        "org.springframework.ai.model.openai.autoconfigure.OpenAiChatAutoConfiguration",
        "org.springframework.ai.model.chat.client.autoconfigure.ChatClientAutoConfiguration",
        "org.springframework.ai.autoconfigure.ollama.OllamaAutoConfiguration"
})
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(prefix = "apiscope", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(ApiScopeProperties.class)
@ComponentScan(
        basePackages = "com.apiscope.core",
        excludeFilters = {
                @ComponentScan.Filter(
                        type = FilterType.ASSIGNABLE_TYPE,
                        classes = VectorStoreConfig.class
                ),
                // LlmAdapter is declared as a @Bean below instead: its
                // @ConditionalOnBean(ChatClient.Builder.class) is not reliably
                // evaluated for component-scanned classes, so without an LLM
                // provider it could register and fail startup instead of
                // leaving LlmPort absent for the "AI chat is not configured"
                // fallback in ApiScopeChatService.
                @ComponentScan.Filter(
                        type = FilterType.ASSIGNABLE_TYPE,
                        classes = LlmAdapter.class
                )
        }
)
@Import(ApiScopeAutoConfiguration.VectorStoreRegistrar.class)
public class ApiScopeAutoConfiguration {

    /**
     * Host-provided LLM adapter: only when no provider was explicitly
     * selected via {@code apiscope.llm.provider} (original behaviour) and a
     * {@link ChatClient.Builder} bean exists. When a provider is selected,
     * the per-provider configuration in {@code com.apiscope.autoconfigure.llm}
     * registers the {@link LlmPort} instead — and if that provider cannot be
     * constructed (missing API key, invalid value, missing dependency), no
     * {@link LlmPort} is registered at all rather than silently falling back
     * to a host model the user did not choose. Either way,
     * {@code ApiScopeChatService} serves its "AI chat is not configured"
     * fallback via {@code ObjectProvider<LlmPort>} and the status endpoint
     * explains the state.
     */
    @Bean
    @Conditional(LlmChatNotSelectedCondition.class)
    @ConditionalOnBean(ChatClient.Builder.class)
    @ConditionalOnMissingBean(LlmPort.class)
    public LlmAdapter llmAdapter(ChatClient.Builder chatClientBuilder,
                                 ObjectProvider<LlmUsageRecorder> usageRecorder) {
        return new LlmAdapter(chatClientBuilder,
                usageRecorder.getIfAvailable(), "host", null);
    }

    /**
     * Registers VectorStoreConfig only when SimpleVectorStore is on the classpath.
     * Kept as a separate inner class so the @ConditionalOnClass is evaluated
     * BEFORE Spring attempts to load VectorStoreConfig — preventing the
     * NoClassDefFoundError: SimpleVectorStore crash on apps without spring-ai-vector-store.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = "apiscope", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    @ConditionalOnClass(name = "org.springframework.ai.vectorstore.SimpleVectorStore")
    @Import(VectorStoreConfig.class)
    static class VectorStoreRegistrar {}
}
