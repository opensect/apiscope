package com.apiscope.core.testing;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Map;

/**
 * Response of {@code POST /apiscope/api/testing/mock-data}. Values only —
 * generating mock data never sends the request; the user reviews, edits,
 * then clicks Send in the UI.
 *
 * @param source   always {@code "llm"} — the configured LLM is the only
 *                 generator; failures are errors, never fallback values
 * @param provider LLM provider that produced the values
 *                 ({@code ollama|openai|groq|gemini}), or null for
 *                 host-provided models APIScope cannot name
 * @param message  plain-English explanation shown in the UI
 * @param values   generated inputs, keyed exactly like the execute request
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record MockDataResponse(String source, String provider, String message, Values values) {

    /** Generated inputs. Param/header values are strings; body is a JSON object or null. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Values(Map<String, Object> pathParams,
                         Map<String, Object> queryParams,
                         Map<String, Object> headers,
                         Map<String, Object> body) {}
}
