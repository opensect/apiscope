package com.apiscope.flow.serializer;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Secret-looking field-name policy for flow step payloads, mirroring
 * the core module's mock-data secret policy (flow has no core
 * dependency, so the small logic is duplicated). Matching is by name
 * <em>tokens</em> (camelCase / snake_case split), not substrings, and
 * a measure suffix makes a name non-secret: {@code tokenCount} and
 * {@code passwordLength} are numbers about a secret, not the secret.
 *
 * <p>Also redacts secret-looking {@code name=value} / {@code name: value}
 * pairs and bearer tokens from free text (exception messages), where
 * structured field filtering cannot reach.</p>
 */
final class SecretRedactor {

    static final String REDACTED = "***";

    private static final Set<String> SECRET_TOKENS = Set.of(
            "password", "passwd", "pwd", "token", "secret",
            "authorization", "credential", "credentials", "apikey",
            "cookie", "session");
    private static final Set<String> KEY_PREFIXES = Set.of(
            "api", "access", "private", "auth", "secret", "session");
    private static final Set<String> MEASURE_TOKENS = Set.of(
            "count", "length", "size", "total", "number", "amount",
            "type", "kind", "format", "expiry", "expires", "ttl", "age",
            "required", "enabled", "present", "exists");

    private static final Pattern BEARER = Pattern.compile(
            "(?i)\\bBearer\\s+[A-Za-z0-9._~+/=-]+");
    private static final Pattern NAME_VALUE = Pattern.compile(
            "(?i)\\b(password|passwd|pwd|token|secret|api[-_ ]?key|"
                    + "authorization|credential|cookie)\\b(\\s*[:=]\\s*)"
                    + "(\"[^\"]*\"|'[^']*'|\\S+)");

    private SecretRedactor() {}

    static boolean isSecretName(String name) {
        List<String> tokens = tokens(name);
        for (int i = 0; i < tokens.size(); i++) {
            String token = tokens.get(i);
            boolean secretToken = SECRET_TOKENS.contains(token)
                    || ("key".equals(token) && i > 0
                            && KEY_PREFIXES.contains(tokens.get(i - 1)));
            if (!secretToken) continue;
            for (int j = i + 1; j < tokens.size(); j++) {
                if (MEASURE_TOKENS.contains(tokens.get(j))) return false;
            }
            return true;
        }
        return false;
    }

    /** Redact bearer tokens only; safe to apply to JSON text. */
    static String redactBearer(String text) {
        return text == null ? null
                : BEARER.matcher(text).replaceAll("Bearer " + REDACTED);
    }

    /** Redact bearer tokens and secret name=value pairs in free text. */
    static String redactText(String text) {
        if (text == null) return null;
        String result = BEARER.matcher(text).replaceAll("Bearer " + REDACTED);
        return NAME_VALUE.matcher(result)
                .replaceAll("$1$2" + REDACTED);
    }

    /** Name tokens: camelCase and non-alphanumeric boundaries, lower-cased. */
    static List<String> tokens(String name) {
        if (name == null || name.isBlank()) return List.of();
        String spaced = name.replaceAll("([a-z0-9])([A-Z])", "$1 $2")
                .replaceAll("([A-Z]+)([A-Z][a-z])", "$1 $2");
        List<String> tokens = new ArrayList<>();
        for (String raw : spaced.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (!raw.isEmpty()) tokens.add(raw);
        }
        return tokens;
    }
}
