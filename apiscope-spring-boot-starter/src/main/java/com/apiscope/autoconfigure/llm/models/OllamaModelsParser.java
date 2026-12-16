package com.apiscope.autoconfigure.llm.models;

import com.apiscope.core.llm.models.LlmModelInfo;
import com.apiscope.core.llm.models.ModelCatalogException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Parses Ollama's {@code GET /api/tags} response ({@code models[].name}
 * plus {@code details} such as parameter size and quantisation, folded
 * into the description). Ollama does not declare per-model capability, so
 * it is inferred from the name: names containing {@code embed} are
 * embedding models, the rest chat models — a documented heuristic, with
 * the exact id remaining the source of truth for configuration.
 */
final class OllamaModelsParser {

    private final ObjectMapper objectMapper = new ObjectMapper();

    List<LlmModelInfo> parse(String json) {
        JsonNode root;
        try {
            root = objectMapper.readTree(json);
        } catch (JsonProcessingException ex) {
            throw new ModelCatalogException(ModelCatalogException.Kind.UPSTREAM_ERROR,
                    "Ollama returned an unreadable model list — try again shortly.");
        }
        List<LlmModelInfo> models = new ArrayList<>();
        JsonNode entries = root.path("models");
        if (entries.isArray()) {
            entries.forEach(entry -> {
                JsonNode name = entry.get("name");
                if (name == null || !name.isTextual() || name.asText().isBlank()) return;
                String id = name.asText().trim();
                boolean embedding = id.toLowerCase(Locale.ROOT).contains("embed");
                models.add(new LlmModelInfo(id, id, describe(entry.path("details")),
                        null, null, List.of(), !embedding, embedding, false, false));
            });
        }
        return List.copyOf(models);
    }

    /** "llama · 8.0B · Q4_K_M" from details, or null when absent. */
    private static String describe(JsonNode details) {
        List<String> parts = new ArrayList<>();
        for (String field : List.of("family", "parameter_size", "quantization_level")) {
            JsonNode value = details.get(field);
            if (value != null && value.isTextual() && !value.asText().isBlank()) {
                parts.add(value.asText());
            }
        }
        return parts.isEmpty() ? null : String.join(" · ", parts);
    }
}
