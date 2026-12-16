package com.apiscope.autoconfigure.llm.models;

import com.apiscope.core.llm.LlmProviderDefinitions;
import com.apiscope.core.llm.models.LlmModelCatalog;
import com.apiscope.core.llm.models.LlmModelCatalogs;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ServiceLoader registration guard: every provider definition shipped in
 * the starter must have a matching model catalogue, so the models
 * endpoint can never silently lack a provider the starter advertises.
 */
class ModelCatalogRegistrationTest {

    @Test
    @DisplayName("every registered provider has exactly one model catalogue")
    void cataloguesCoverAllProviders() {
        List<String> providers = LlmProviderDefinitions.load().stream()
                .map(definition -> definition.provider())
                .toList();
        List<String> catalogues = LlmModelCatalogs.load().stream()
                .map(LlmModelCatalog::provider)
                .toList();

        assertThat(providers).containsExactlyInAnyOrder(
                "ollama", "openai", "groq", "gemini");
        assertThat(catalogues).containsExactlyInAnyOrderElementsOf(providers);
    }
}
