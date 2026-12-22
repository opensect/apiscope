package com.apiscope.core.aiservice.embedded;

import java.util.regex.Pattern;

/** Redacts secrets from child-process log lines before they reach host logs. */
final class SecretRedactor {

    private static final Pattern BEARER =
            Pattern.compile("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]+");
    // key=value, key: value, and JSON-quoted forms ("apiKey": "value",
    // 'token': 'value'); the value stops at quotes/commas/brackets so
    // the surrounding structure stays readable.
    private static final Pattern KEY_VALUE = Pattern.compile(
            "(?i)((?:api[_-]?key|access[_-]?token|refresh[_-]?token|token"
                    + "|secret|password|passwd|authorization"
                    + "|x-apiscope-[a-z-]*token)"
                    + "[\"']?\\s*[:=]\\s*)"
                    + "(?:\"[^\"]*\"|'[^']*'|[^\"'\\s,}\\]]+)");
    // Credentials embedded in a URL: https://user:password@host/...
    private static final Pattern URL_USERINFO = Pattern.compile(
            "(?i)([a-z][a-z0-9+.-]*://)[^/@\\s]+@");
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
        safe = URL_USERINFO.matcher(safe).replaceAll("$1***@");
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
