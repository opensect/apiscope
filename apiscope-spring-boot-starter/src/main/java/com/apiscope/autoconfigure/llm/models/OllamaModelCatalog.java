package com.apiscope.autoconfigure.llm.models;

import com.apiscope.core.llm.models.LlmModelCatalog;
import com.apiscope.core.llm.models.LlmModelInfo;
import com.apiscope.core.llm.models.ModelCatalogRequest;

import java.util.List;
import java.util.Map;

/**
 * Lists locally installed Ollama models via {@code GET {base}/api/tags}
 * (no API key). An unreachable Ollama answers with a plain-English
 * "could not be reached" error naming the base-URL property to check.
 */
public final class OllamaModelCatalog implements LlmModelCatalog {

    private final ModelCatalogHttp http;
    private final OllamaModelsParser parser = new OllamaModelsParser();

    public OllamaModelCatalog() {
        this(ModelCatalogHttp.jdk());
    }

    OllamaModelCatalog(ModelCatalogHttp http) {
        this.http = http;
    }

    @Override
    public String provider() {
        return "ollama";
    }

    @Override
    public List<LlmModelInfo> listModels(ModelCatalogRequest request) {
        String base = request.baseUrl() == null ? "" : request.baseUrl().trim();
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        String body = http.get(base + "/api/tags", Map.of(),
                request.timeoutSeconds(), "Ollama");
        return parser.parse(body);
    }
}
