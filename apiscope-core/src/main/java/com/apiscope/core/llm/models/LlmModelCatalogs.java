package com.apiscope.core.llm.models;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;

/**
 * Discovers {@link LlmModelCatalog}s registered by provider files via
 * {@code META-INF/services/com.apiscope.core.llm.models.LlmModelCatalog}.
 * Core depends only on this abstraction, never on concrete provider
 * classes. Discovery failure (or core used without the starter) yields an
 * empty list; the catalog service then reports listing as unavailable
 * instead of crashing the host app.
 */
public final class LlmModelCatalogs {

    private static final Logger log = LoggerFactory.getLogger(LlmModelCatalogs.class);

    private static volatile List<LlmModelCatalog> cached;

    private LlmModelCatalogs() {}

    /** All registered provider catalogues, in registration order. */
    public static List<LlmModelCatalog> load() {
        List<LlmModelCatalog> result = cached;
        if (result == null) {
            synchronized (LlmModelCatalogs.class) {
                result = cached;
                if (result == null) {
                    result = discover();
                    cached = result;
                }
            }
        }
        return result;
    }

    private static List<LlmModelCatalog> discover() {
        try {
            return ServiceLoader.load(LlmModelCatalog.class).stream()
                    .map(ServiceLoader.Provider::get)
                    .toList();
        } catch (ServiceConfigurationError | RuntimeException ex) {
            log.warn("[APIScope] Could not load LLM model catalogues: {}",
                    ex.getMessage());
            return List.of();
        }
    }
}
