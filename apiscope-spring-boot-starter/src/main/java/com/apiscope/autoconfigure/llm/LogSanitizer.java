package com.apiscope.autoconfigure.llm;

import java.net.URI;

/**
 * Sanitizes operator-supplied values before they are logged: model
 * names have control characters (log forging via newlines) stripped
 * and are length-capped; base URLs lose any userinfo
 * ({@code https://user:pass@host}), query and fragment, which can
 * carry credentials.
 */
final class LogSanitizer {

    private static final int MAX_MODEL_CHARS = 100;

    private LogSanitizer() {}

    static String model(String model) {
        if (model == null) return null;
        StringBuilder out = new StringBuilder(model.length());
        for (int i = 0; i < model.length() && out.length() < MAX_MODEL_CHARS; i++) {
            char c = model.charAt(i);
            out.append(c < 0x20 || c == 0x7F ? '?' : c);
        }
        return out.toString();
    }

    static String baseUrl(String baseUrl) {
        if (baseUrl == null) return null;
        try {
            URI uri = URI.create(baseUrl.trim());
            if (uri.getScheme() == null || uri.getHost() == null) {
                return "(configured base URL)";
            }
            StringBuilder out = new StringBuilder()
                    .append(uri.getScheme()).append("://").append(uri.getHost());
            if (uri.getPort() > 0) out.append(':').append(uri.getPort());
            if (uri.getPath() != null) out.append(uri.getPath());
            return out.toString();
        } catch (RuntimeException ex) {
            return "(configured base URL)";
        }
    }
}
