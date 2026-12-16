package com.apiscope.core.llm.models;

import java.util.List;

/**
 * One model a provider's API key can use, as reported by that provider's
 * list-models call. {@code id} is the exact value to put in
 * {@code apiscope.llm.chat-model} / {@code apiscope.llm.embedding-model}
 * (any provider resource prefix such as Gemini's {@code models/} is already
 * stripped). Token limits are {@code null} when the provider does not
 * report them (OpenAI-compatible lists, Ollama). {@code chat} /
 * {@code embedding} are capability flags derived from the provider's own
 * metadata. {@code configuredChat} / {@code configuredEmbedding} mark the
 * models this app is currently configured to use; provider catalogues
 * return them {@code false} and the catalog service sets them.
 */
public record LlmModelInfo(
        String id,
        String displayName,
        String description,
        Integer inputTokenLimit,
        Integer outputTokenLimit,
        List<String> supportedMethods,
        boolean chat,
        boolean embedding,
        boolean configuredChat,
        boolean configuredEmbedding) {

    public LlmModelInfo {
        supportedMethods = supportedMethods == null
                ? List.of() : List.copyOf(supportedMethods);
    }

    /** Copy with the configured-model markers applied. */
    public LlmModelInfo withConfigured(boolean configuredChat, boolean configuredEmbedding) {
        return new LlmModelInfo(id, displayName, description, inputTokenLimit,
                outputTokenLimit, supportedMethods, chat, embedding,
                configuredChat, configuredEmbedding);
    }
}
