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
 * Parses an OpenAI-compatible {@code GET {base}/models} response
 * ({@code data[].id}, used by OpenAI and Groq). That API reports ids only
 * — no display names, descriptions, or token limits — so those stay
 * {@code null} rather than being invented. Capability is inferred
 * conservatively from the id: ids containing {@code embed} are embedding
 * models, everything else is treated as chat-capable (Groq's catalogue is
 * chat-only; OpenAI non-chat ids such as image/audio models will show as
 * chat — the id itself remains the source of truth for configuration).
 */
final class OpenAiModelsParser {

    private final ObjectMapper objectMapper = new ObjectMapper();

    List<LlmModelInfo> parse(String json, String providerLabel) {
        JsonNode root;
        try {
            root = objectMapper.readTree(json);
        } catch (JsonProcessingException ex) {
            throw new ModelCatalogException(ModelCatalogException.Kind.UPSTREAM_ERROR,
                    providerLabel + " returned an unreadable model list — "
                            + "try again shortly.");
        }
        List<LlmModelInfo> models = new ArrayList<>();
        JsonNode data = root.path("data");
        if (data.isArray()) {
            data.forEach(entry -> {
                JsonNode idNode = entry.get("id");
                if (idNode == null || !idNode.isTextual() || idNode.asText().isBlank()) return;
                String id = idNode.asText().trim();
                boolean embedding = id.toLowerCase(Locale.ROOT).contains("embed");
                models.add(new LlmModelInfo(id, id, null, null, null,
                        List.of(), !embedding, embedding, false, false));
            });
        }
        return List.copyOf(models);
    }
}
