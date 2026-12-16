package com.apiscope.autoconfigure.llm;

import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;


/**
 * Shared context runner for provider auto-configuration tests. Fake keys
 * only; model construction makes no network calls. Env-var keys are
 * explicitly blanked where a test depends on a key being absent, so a
 * developer/CI environment exporting {@code GEMINI_API_KEY} etc. cannot
 * change the outcome.
 */
abstract class LlmProviderTestSupport {

    protected final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    LlmProviderInfoAutoConfiguration.class,
                    OllamaLlmProviderConfig.class,
                    OpenAiLlmProviderConfig.class,
                    GroqLlmProviderConfig.class,
                    GeminiLlmProviderConfig.class));
}
