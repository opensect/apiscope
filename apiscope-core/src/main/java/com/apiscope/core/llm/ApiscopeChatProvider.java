package com.apiscope.core.llm;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a bean method as the chat side of one LLM provider
 * ({@code ollama|openai|groq|gemini}); read by
 * {@link ApiscopeChatProviderCondition}.
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface ApiscopeChatProvider {
    String value();
}
