package com.apiscope.core.aiservice;

import com.apiscope.core.model.ChatStreamEvent;

/** Incremental SSE parser: event/data lines, blank line dispatches. */
final class ChatSseParser {
    private final AiServiceClient.StreamListener listener;
    private String eventName = "message";
    private final StringBuilder data = new StringBuilder();
    private boolean sawData;
    private boolean terminated;

    ChatSseParser(AiServiceClient.StreamListener listener) {
        this.listener = listener;
    }

    void accept(String line) {
        if (terminated) return;
        if (line.isEmpty()) {
            dispatch();
        } else if (line.startsWith("event:")) {
            eventName = line.substring(6).trim();
        } else if (line.startsWith("data:")) {
            // SSE: one optional leading space is framing; the rest
            // (including token-leading spaces) is data.
            String value = line.substring(5);
            if (value.startsWith(" ")) value = value.substring(1);
            if (sawData) data.append('\n');
            data.append(value);
            sawData = true;
        }
        // Comments (":...") and other fields are ignored.
    }

    void finish() {
        if (terminated) return;
        dispatch();
        if (!terminated) {
            terminated = true;
            listener.onComplete();
        }
    }

    private void dispatch() {
        if (!sawData) {
            eventName = "message";
            return;
        }
        String type = eventName;
        String payload = data.toString();
        eventName = "message";
        data.setLength(0);
        sawData = false;
        if ("done".equals(type)) {
            terminated = true;
            listener.onComplete();
        } else if ("sources".equals(type) || "token".equals(type)
                || "error".equals(type)) {
            listener.onEvent(new ChatStreamEvent(type, payload));
            if ("error".equals(type)) {
                terminated = true;
                listener.onComplete();
            }
        }
        // Unknown event types are dropped, never forwarded blindly.
    }
}
