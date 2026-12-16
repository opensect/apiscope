package com.apiscope.autoconfigure.llm.models;

import com.apiscope.core.llm.models.LlmModelInfo;
import com.apiscope.core.llm.models.ModelCatalogException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;

/**
 * Parses one page of Gemini's native {@code GET /v1beta/models} response
 * ({@code models[]}, {@code nextPageToken}) into {@link LlmModelInfo}s.
 * Kept separate from the HTTP call so it is unit-testable with recorded
 * payloads. Defensive by design: unknown fields are ignored, missing
 * optional fields become {@code null}/empty, and entries without a usable
 * name are skipped rather than failing the whole list.
 *
 * <p>Capability derivation from {@code supportedGenerationMethods}:
 * {@code generateContent}/{@code generateMessage} → chat,
 * {@code embedContent} → embedding. The {@code models/} resource prefix
 * is stripped so {@code id} is exactly what belongs in
 * {@code apiscope.llm.chat-model}.</p>
 */
final class GeminiModelsParser {

    /** One parsed page; {@code nextPageToken} is null on the last page. */
    record Page(List<LlmModelInfo> models, String nextPageToken) {}

    private final ObjectMapper objectMapper = new ObjectMapper();

    Page parsePage(String json) {
        JsonNode root;
        try {
            root = objectMapper.readTree(json);
        } catch (JsonProcessingException ex) {
            throw new ModelCatalogException(ModelCatalogException.Kind.UPSTREAM_ERROR,
                    "Gemini returned an unreadable model list — try again shortly.");
        }
        List<LlmModelInfo> models = new ArrayList<>();
        JsonNode entries = root.path("models");
        if (entries.isArray()) {
            entries.forEach(entry -> {
                LlmModelInfo model = parseModel(entry);
                if (model != null) models.add(model);
            });
        }
        String nextPageToken = textOrNull(root.get("nextPageToken"));
        return new Page(List.copyOf(models),
                nextPageToken == null || nextPageToken.isBlank() ? null : nextPageToken);
    }

    private LlmModelInfo parseModel(JsonNode entry) {
        String name = textOrNull(entry.get("name"));
        if (name == null || name.isBlank()) return null;
        String id = name.startsWith("models/") ? name.substring("models/".length()) : name;
        if (id.isBlank()) return null;

        List<String> methods = new ArrayList<>();
        JsonNode supported = entry.path("supportedGenerationMethods");
        if (supported.isArray()) {
            supported.forEach(method -> {
                if (method.isTextual() && !method.asText().isBlank()) {
                    methods.add(method.asText());
                }
            });
        }
        String displayName = textOrNull(entry.get("displayName"));
        return new LlmModelInfo(
                id,
                displayName == null || displayName.isBlank() ? id : displayName,
                textOrNull(entry.get("description")),
                intOrNull(entry.get("inputTokenLimit")),
                intOrNull(entry.get("outputTokenLimit")),
                methods,
                methods.contains("generateContent") || methods.contains("generateMessage"),
                methods.contains("embedContent"),
                false, false);
    }

    private static String textOrNull(JsonNode node) {
        return node != null && node.isTextual() ? node.asText() : null;
    }

    private static Integer intOrNull(JsonNode node) {
        return node != null && node.isNumber() ? node.asInt() : null;
    }
}
