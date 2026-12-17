package com.apiscope.core.chat;

/**
 * The LLM call behind a chat answer failed. Carries a plain-English
 * message and the stable {@code kind} used in the
 * {@code {error, kind}} error contract (mirroring mock-data), so the UI
 * can tell an LLM failure apart from a generic server error. The cause
 * is logged server-side only; its message is never returned.
 */
public class ChatLlmException extends RuntimeException {

    public static final String KIND = "llm-error";
    public static final String MESSAGE =
            "The AI model could not answer right now. Check that the LLM "
                    + "provider is reachable and its API key is valid, then "
                    + "try again.";

    public ChatLlmException(Throwable cause) {
        super(MESSAGE, cause);
    }

    public String kind() {
        return KIND;
    }
}
