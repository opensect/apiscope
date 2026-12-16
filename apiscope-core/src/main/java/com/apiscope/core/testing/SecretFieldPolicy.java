package com.apiscope.core.testing;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Secret-looking field names always get an obvious placeholder in generated
 * mock data — never a value invented by the LLM, which could look like a
 * real credential. Applied to params, headers and body fields alike.
 */
final class SecretFieldPolicy {

    private static final Pattern SECRET_NAME = Pattern.compile(
            "password|passwd|pwd|token|secret|api[-_]?key|access[-_]?key|private[-_]?key"
                    + "|authorization|credential|auth[-_]?key",
            Pattern.CASE_INSENSITIVE);

    private SecretFieldPolicy() {}

    static boolean isSecret(String name) {
        return name != null && SECRET_NAME.matcher(name).find();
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
