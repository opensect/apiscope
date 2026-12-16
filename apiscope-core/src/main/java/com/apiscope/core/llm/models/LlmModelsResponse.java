package com.apiscope.core.llm.models;

import java.util.List;

/**
 * Response of {@code GET /apiscope/api/llm/models}: the models the
 * configured API key for {@code provider} can use, plus the chat/embedding
 * model names this app is configured with for that provider ({@code null}
 * when that side uses a different provider), so the UI can highlight the
 * current choice. Never contains an API key. Models are sorted
 * chat-capable first, then embedding-only, then the rest, alphabetical by
 * id within each group.
 */
public record LlmModelsResponse(
        String provider,
        String configuredChatModel,
        String configuredEmbeddingModel,
        List<LlmModelInfo> models) {

    public LlmModelsResponse {
        models = models == null ? List.of() : List.copyOf(models);
    }
}
