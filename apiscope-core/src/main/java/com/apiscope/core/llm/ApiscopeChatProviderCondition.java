package com.apiscope.core.llm;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

import java.util.Map;

/**
 * Matches when the resolved chat provider (see {@link LlmSettings}) is the
 * provider named by {@link ApiscopeChatProvider} and that side is usable
 * (valid provider, API key present when required). A missing key therefore
 * registers no chat bean at all — the host app still starts and the status
 * endpoint reports the side as not configured.
 */
public class ApiscopeChatProviderCondition implements Condition {

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        Map<String, Object> attributes = metadata.getAnnotationAttributes(
                ApiscopeChatProvider.class.getName());
        if (attributes == null) return false;
        LlmSettings.Side chat = LlmSettings.resolve(context.getEnvironment()).chat();
        return chat.usable() && chat.provider().equals(attributes.get("value"));
    }
}
