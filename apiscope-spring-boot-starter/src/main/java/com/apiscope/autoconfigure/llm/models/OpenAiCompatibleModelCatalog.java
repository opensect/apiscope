package com.apiscope.autoconfigure.llm.models;

import com.apiscope.core.llm.models.LlmModelCatalog;
import com.apiscope.core.llm.models.ModelCatalogException;
import com.apiscope.core.llm.models.LlmModelInfo;
import com.apiscope.core.llm.models.ModelCatalogRequest;

import java.util.List;
import java.util.Map;

/**
 * Lists models from an OpenAI-compatible {@code GET {base}/models}
 * endpoint with a Bearer key. Shared by the OpenAI and Groq catalogues —
 * each provider still gets its own small file (see
 * {@link OpenAiModelCatalog} / {@link GroqModelCatalog}) so registration
 * stays one class per provider.
 */
abstract class OpenAiCompatibleModelCatalog implements LlmModelCatalog {

    private final ModelCatalogHttp http;
    private final OpenAiModelsParser parser = new OpenAiModelsParser();

    protected OpenAiCompatibleModelCatalog() {
        this(ModelCatalogHttp.jdk());
    }

    OpenAiCompatibleModelCatalog(ModelCatalogHttp http) {
        this.http = http;
    }

    /** Display name for error messages, e.g. "Groq". */
    protected abstract String providerLabel();

    @Override
    public List<LlmModelInfo> listModels(ModelCatalogRequest request) {
        if (request.apiKey() == null || request.apiKey().isBlank()) {
            throw new ModelCatalogException(
                    ModelCatalogException.Kind.NOT_CONFIGURED,
                    "No " + providerLabel() + " API key is configured — set "
                            + "apiscope.llm.api-key or the provider's API-key "
                            + "environment variable, then try again.");
        }
        String base = request.baseUrl() == null ? "" : request.baseUrl().trim();
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        String body = http.get(base + "/models",
                Map.of("Authorization", "Bearer " + request.apiKey()),
                request.timeoutSeconds(), providerLabel());
        return parser.parse(body, providerLabel());
    }
}
