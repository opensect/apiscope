package com.apiscope.core.llm;

import org.springframework.ai.embedding.EmbeddingModel;

/**
 * Holder for the embedding model APIScope constructed for an explicitly
 * selected provider ({@code apiscope.llm.provider} /
 * {@code apiscope.llm.embedding-provider}).
 *
 * <p>The model is deliberately <b>not</b> registered as a plain
 * {@link EmbeddingModel} bean: that would make host code injecting
 * {@code EmbeddingModel} by type ambiguous and could hijack the host app's
 * own embedding wiring. Only APIScope's vector store consumes this holder.
 * Likewise, provider chat models are exposed only as APIScope's
 * {@code LlmPort}, never as {@code ChatModel} beans.</p>
 */
public record ApiscopeEmbeddingModel(EmbeddingModel model) {}
