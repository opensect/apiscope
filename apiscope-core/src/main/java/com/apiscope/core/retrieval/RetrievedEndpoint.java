package com.apiscope.core.retrieval;

import com.apiscope.core.model.ChatResponse;

/**
 * One endpoint candidate after hybrid retrieval and reranking.
 * {@code score} is the final 0–1 relevance score; {@code text} is the
 * document text passed to the LLM as context.
 */
public record RetrievedEndpoint(String method, String path, String text, double score) {

    public ChatResponse.Source source() {
        return new ChatResponse.Source(method, path);
    }
}
