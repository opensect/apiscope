package com.apiscope.core.model;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * Request body for the {@code POST /apiscope/api/chat} endpoint.
 *
 * <p>{@code history} is additive and optional: recent turns
 * ({@code [{role, content}]}) let follow-up questions ("what about its
 * delete endpoint?") retrieve the right endpoints. Only the last few turns
 * are used, and only to expand the retrieval query.</p>
 *
 * <p>Example JSON body:
 * <pre>{@code {"question": "How do I create a new payment?",
 *  "history": [{"role": "user", "content": "Show payment endpoints"}]}}</pre>
 */
public record ChatRequest(
        @NotBlank(message = "Question must not be blank")
        @Size(max = 2000, message = "Question must not exceed 2000 characters")
        String question,

        @Valid
        @Size(max = 10, message = "History must not exceed 10 messages")
        List<HistoryMessage> history
) {

    public ChatRequest {
        // Null turns are dropped instead of failing deserialization with
        // an NPE (List.copyOf rejects null elements); a turn with a null
        // role/content is rejected by validation below with a 400.
        history = history == null ? List.of()
                : history.stream().filter(java.util.Objects::nonNull).toList();
    }

    /** Compatibility constructor predating conversation history. */
    public ChatRequest(String question) {
        this(question, List.of());
    }

    /** One previous turn. Roles are {@code user} or {@code assistant}. */
    public record HistoryMessage(
            @NotBlank(message = "Role must be user or assistant")
            @Pattern(regexp = "user|assistant", message = "Role must be user or assistant")
            String role,

            @NotBlank(message = "History content must not be blank")
            @Size(max = 2000, message = "History content must not exceed 2000 characters")
            String content
    ) {}
}
