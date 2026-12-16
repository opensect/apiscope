package com.apiscope.core.retrieval;

import com.apiscope.core.model.ChatResponse;
import com.apiscope.core.peers.ServiceNames;

/**
 * One endpoint candidate after hybrid retrieval and reranking.
 * {@code score} is the final 0–1 relevance score; {@code text} is the
 * document text passed to the LLM as context; {@code serviceName} is the
 * owning service in a multi-service index ({@code "local"} for this
 * application), so the same method+path from two services stays distinct.
 */
public record RetrievedEndpoint(String method, String path, String text,
                                double score, String serviceName) {

    public RetrievedEndpoint {
        serviceName = ServiceNames.display(serviceName);
    }

    /** Compatibility constructor predating multi-service retrieval. */
    public RetrievedEndpoint(String method, String path, String text, double score) {
        this(method, path, text, score, ServiceNames.LOCAL);
    }

    public ChatResponse.Source source() {
        return new ChatResponse.Source(method, path, serviceName);
    }
}
