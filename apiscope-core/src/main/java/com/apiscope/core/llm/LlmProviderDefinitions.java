package com.apiscope.core.llm;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;

/**
 * Discovers {@link LlmProviderDefinition}s registered by provider files via
 * {@code META-INF/services/com.apiscope.core.llm.LlmProviderDefinition}.
 * Core selection logic depends only on this abstraction, never on concrete
 * provider classes or SDKs.
 *
 * <p>Discovery failure (or no starter on the classpath) yields an empty
 * list; selection then reports the provider as unavailable instead of
 * crashing the host app.</p>
 */
public final class LlmProviderDefinitions {

    private static final Logger log = LoggerFactory.getLogger(LlmProviderDefinitions.class);

    private static volatile List<LlmProviderDefinition> cached;

    private LlmProviderDefinitions() {}

    /** All registered provider definitions, in registration order. */
    public static List<LlmProviderDefinition> load() {
        List<LlmProviderDefinition> result = cached;
        if (result == null) {
            synchronized (LlmProviderDefinitions.class) {
                result = cached;
                if (result == null) {
                    result = discover();
                    cached = result;
                }
            }
        }
        return result;
    }

    private static List<LlmProviderDefinition> discover() {
        try {
            return ServiceLoader.load(LlmProviderDefinition.class).stream()
                    .map(ServiceLoader.Provider::get)
                    .toList();
        } catch (ServiceConfigurationError | RuntimeException ex) {
            log.warn("[APIScope] Could not load LLM provider definitions: {}",
                    ex.getMessage());
            return List.of();
        }
    }
}
