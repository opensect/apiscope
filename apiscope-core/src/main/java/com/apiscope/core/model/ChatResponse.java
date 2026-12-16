package com.apiscope.core.model;

import java.util.List;

/**
 * Response body returned by the {@code POST /apiscope/api/chat} endpoint.
 *
 * @param answer  the LLM-generated answer (or a friendly fallback message)
 * @param sources endpoints retrieved for this answer, attached server-side
 *                whether or not the LLM remembered to cite them
 */
public record ChatResponse(String answer, List<Source> sources) {

    public ChatResponse {
        sources = sources == null ? List.of() : List.copyOf(sources);
    }

    /** Compatibility constructor predating source references. */
    public ChatResponse(String answer) {
        this(answer, List.of());
    }

    /** One retrieved endpoint cited as a source. */
    public record Source(String method, String path) {}
}
