package com.apiscope.sample.security;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Demo credentials for the {@code security-demo} profile —
 * {@code sample.security.*}. Defaults exist only so the demo runs out of
 * the box; override them via environment variables anywhere real, and
 * never ship demo passwords to production.
 */
@ConfigurationProperties(prefix = "sample.security")
public record SecurityDemoProperties(
        @DefaultValue("admin") String adminUsername,
        @DefaultValue("admin123") String adminPassword,
        @DefaultValue("user") String userUsername,
        @DefaultValue("user123") String userPassword) {

    public SecurityDemoProperties {
        adminUsername = requireNonBlank(adminUsername, "sample.security.admin-username");
        adminPassword = requireNonBlank(adminPassword, "sample.security.admin-password");
        userUsername = requireNonBlank(userUsername, "sample.security.user-username");
        userPassword = requireNonBlank(userPassword, "sample.security.user-password");
        if (adminUsername.equals(userUsername)) {
            // InMemoryUserDetailsManager would silently keep only one of
            // the two users, so the demo would behave confusingly.
            throw new IllegalStateException("sample.security.admin-username and "
                    + "sample.security.user-username must be different "
                    + "(both are '" + adminUsername + "')");
        }
    }

    private static String requireNonBlank(String value, String property) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(property + " must not be blank "
                    + "when the security-demo profile is active");
        }
        return value.trim();
    }
}
