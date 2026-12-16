package com.apiscope.core.llm;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Matches when {@code apiscope.llm.provider} is unset, so APIScope should
 * use the host app's own {@code ChatClient.Builder} (original behaviour).
 * When a provider is explicitly selected — even an invalid one, or one
 * whose API key is missing — the host fallback is suppressed so a typo or
 * missing key is reported honestly instead of silently using another model.
 */
public class LlmChatNotSelectedCondition implements Condition {

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        return !LlmSettings.resolve(context.getEnvironment()).chatSelected();
    }
}
