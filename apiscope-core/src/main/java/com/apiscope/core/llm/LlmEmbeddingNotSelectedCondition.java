package com.apiscope.core.llm;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Matches when neither {@code apiscope.llm.provider} nor
 * {@code apiscope.llm.embedding-provider} is set, so APIScope's vector
 * store should use the host app's own {@code EmbeddingModel} bean. When an
 * embedding provider is selected (explicitly or via the chat provider), the
 * host embedding bean is never used for APIScope's index.
 */
public class LlmEmbeddingNotSelectedCondition implements Condition {

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        return !LlmSettings.resolve(context.getEnvironment()).embeddingSelected();
    }
}
