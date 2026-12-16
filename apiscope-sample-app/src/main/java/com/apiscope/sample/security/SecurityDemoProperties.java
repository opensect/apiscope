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
}
