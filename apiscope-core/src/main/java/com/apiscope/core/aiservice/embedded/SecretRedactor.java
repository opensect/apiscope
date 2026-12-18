package com.apiscope.core.aiservice.embedded;

import java.util.regex.Pattern;

/** Redacts secrets from child-process log lines before they reach host logs. */
final class SecretRedactor {

    private static final Pattern BEARER =
            Pattern.compile("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]+");
    private static final Pattern KEY_VALUE = Pattern.compile(
            "(?i)((?:api[_-]?key|token|secret|password|authorization)"
                    + "\\s*[:=]\\s*)\\S+");
    private static final Pattern GOOGLE_KEY =
            Pattern.compile("AIza[0-9A-Za-z_-]{20,}");
    private static final Pattern OPENAI_KEY =
            Pattern.compile("sk-[0-9A-Za-z_-]{16,}");

    private SecretRedactor() {
    }

    static String redact(String line, String exactSecret, int maxLength) {
        if (line == null) return "";
        String safe = line;
        if (exactSecret != null && !exactSecret.isBlank()) {
            safe = safe.replace(exactSecret, "***");
        }
        safe = BEARER.matcher(safe).replaceAll("$1***");
        safe = KEY_VALUE.matcher(safe).replaceAll("$1***");
        safe = GOOGLE_KEY.matcher(safe).replaceAll("***");
        safe = OPENAI_KEY.matcher(safe).replaceAll("***");
        if (safe.length() > maxLength) {
            safe = safe.substring(0, maxLength) + "…[truncated]";
        }
        return safe;
    }
}
