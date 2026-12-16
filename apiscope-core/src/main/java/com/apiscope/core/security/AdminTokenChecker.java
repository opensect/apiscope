package com.apiscope.core.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Checks the {@code X-ApiScope-Admin-Token} header against the optional
 * {@code apiscope.admin-token}. The token only counts when one is configured;
 * the comparison is constant-time so it cannot be guessed byte-by-byte via
 * timing. The configured value is trimmed once here (a header value can never
 * carry surrounding spaces) and is never logged or returned.
 */
public class AdminTokenChecker {

    private final String configuredToken;

    public AdminTokenChecker(String configuredToken) {
        this.configuredToken = configuredToken == null || configuredToken.isBlank()
                ? null
                : configuredToken.trim();
    }

    public boolean isConfigured() {
        return configuredToken != null;
    }

    /** True only when a token is configured and the header matches it exactly. */
    public boolean matches(String providedToken) {
        if (configuredToken == null || providedToken == null) return false;
        return MessageDigest.isEqual(
                configuredToken.getBytes(StandardCharsets.UTF_8),
                providedToken.getBytes(StandardCharsets.UTF_8));
    }
}
