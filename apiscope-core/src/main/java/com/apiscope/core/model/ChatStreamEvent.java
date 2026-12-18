package com.apiscope.core.model;

/**
 * One event of a streaming chat answer, passed through from the AI
 * service. {@code type} is {@code "sources"} (data is a JSON array of
 * {@code {method, path, serviceName}}, emitted before the first token),
 * {@code "token"} (data is answer text) or {@code "error"} (data is
 * JSON {@code {error, kind}}).
 */
public record ChatStreamEvent(String type, String data) {

    public static ChatStreamEvent sources(String jsonArray) {
        return new ChatStreamEvent("sources", jsonArray);
    }

    public static ChatStreamEvent token(String text) {
        return new ChatStreamEvent("token", text);
    }

    /** Error event; data is JSON {@code {"error": "...", "kind": "..."}}. */
    public static ChatStreamEvent error(String json) {
        return new ChatStreamEvent("error", json);
    }
}
