package com.apiscope.autoconfigure;

import com.apiscope.core.config.ApiScopeProperties;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.ComponentScan;

/**
 * Registers APIScope in a servlet web application: endpoint scanning,
 * Explorer, API Testing, Flow/tracing/graph support (flow module), the
 * bundled UI, and the thin HTTP client for the separate Python AI
 * service ({@code apiscope.ai-service.*}).
 *
 * <p>There is deliberately no AI wiring here: no chat/embedding model,
 * vector store or provider client is created in Java, and no host bean
 * of those types is read. If the AI service is down, misconfigured or
 * disabled, the host still boots and every non-AI feature works; AI
 * endpoints report {@code ai-service-unavailable} until it answers.</p>
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(prefix = "apiscope", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(ApiScopeProperties.class)
@ComponentScan(basePackages = "com.apiscope.core")
public class ApiScopeAutoConfiguration {
}
