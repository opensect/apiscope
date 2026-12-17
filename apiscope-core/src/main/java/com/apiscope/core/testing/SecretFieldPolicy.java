package com.apiscope.core.testing;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Secret-looking field names always get an obvious placeholder in generated
 * mock data — never a value invented by the LLM, which could look like a
 * real credential. Applied to params, headers and body fields alike.
 *
 * <p>Matching is by name <em>tokens</em> (camelCase / snake_case split),
 * not substrings, and a measure suffix makes a name non-secret:
 * {@code tokenCount}, {@code passwordLength} and {@code tokenExpiry} are
 * numbers about a secret, not the secret itself. A declared non-string
 * type (number, boolean) is likewise never replaced with a placeholder
 * string.</p>
 */
final class SecretFieldPolicy {

    private static final Set<String> SECRET_TOKENS = Set.of(
            "password", "passwd", "pwd", "token", "secret",
            "authorization", "credential", "credentials", "apikey");
    private static final Set<String> KEY_PREFIXES = Set.of(
            "api", "access", "private", "auth", "secret");
    /** Suffixes meaning "a measure of the secret", not the secret. */
    private static final Set<String> MEASURE_TOKENS = Set.of(
            "count", "length", "size", "total", "number", "amount",
            "type", "kind", "format", "expiry", "expires", "ttl", "age",
            "required", "enabled", "present", "exists");

    private SecretFieldPolicy() {}

    static boolean isSecret(String name) {
        List<String> tokens = tokens(name);
        for (int i = 0; i < tokens.size(); i++) {
            String token = tokens.get(i);
            boolean secretToken = SECRET_TOKENS.contains(token)
                    || ("key".equals(token) && i > 0
                            && KEY_PREFIXES.contains(tokens.get(i - 1)));
            if (!secretToken) continue;
            // tokenCount / passwordLength: a measure follows the secret
            // word, so the value is a number about it, not the secret.
            for (int j = i + 1; j < tokens.size(); j++) {
                if (MEASURE_TOKENS.contains(tokens.get(j))) return false;
            }
            return true;
        }
        return false;
    }

    /**
     * Secret check with the declared type: numeric/boolean fields keep
     * their generated value even when the name looks secret
     * ({@code tokenCount: int} must stay a number).
     */
    static boolean isSecret(String name, String declaredType) {
        if (declaredType != null) {
            String lower = declaredType.toLowerCase(Locale.ROOT);
            if (FieldTypes.isIntegral(lower) || FieldTypes.isDecimal(lower)
                    || lower.contains("bool")) {
                return false;
            }
        }
        return isSecret(name);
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

    /** Obvious placeholder for a secret-looking field, shaped by its name. */
    static String placeholder(String name) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (lower.contains("authorization")) return "Bearer test-token-123";
        if (lower.contains("password") || lower.contains("passwd") || lower.contains("pwd")) {
            return "test-password-123";
        }
        if (lower.contains("token")) return "test-token-123";
        if (lower.contains("key")) return "test-api-key-123";
        return "test-secret-123";
    }
}
