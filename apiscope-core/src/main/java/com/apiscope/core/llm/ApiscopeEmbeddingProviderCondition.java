package com.apiscope.core.llm;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

import java.util.Map;

/**
 * Matches when the resolved embedding provider (see {@link LlmSettings},
 * including the Groq-chat → Ollama-embedding default pairing) is the
 * provider named by {@link ApiscopeEmbeddingProvider} and that side is
 * usable. A missing key registers no embedding bean; ingestion then reports
 * {@code unavailable} with an explanation instead of failing in a loop.
 */
public class ApiscopeEmbeddingProviderCondition implements Condition {

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        Map<String, Object> attributes = metadata.getAnnotationAttributes(
                ApiscopeEmbeddingProvider.class.getName());
        if (attributes == null) return false;
        LlmSettings.Side embedding =
                LlmSettings.resolve(context.getEnvironment()).embedding();
        return embedding.usable() && embedding.provider().equals(attributes.get("value"));
    }
}
