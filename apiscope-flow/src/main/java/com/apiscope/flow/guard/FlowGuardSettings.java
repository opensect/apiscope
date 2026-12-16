package com.apiscope.flow.guard;

import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;

import java.util.List;

/**
 * Protection inputs for the flow execute endpoints, read from the same
 * properties the core module binds: {@code apiscope.flow.allow-remote-access}
 * (the execute opt-out), {@code apiscope.admin-token}, and
 * {@code apiscope.rate-limit.trusted-proxies}. Read via Boot's {@link Binder}
 * so comma-separated and YAML-list forms of trusted-proxies both work. The
 * token is never logged or returned — {@link #toString()} masks it.
 */
public record FlowGuardSettings(
        boolean allowRemoteAccess,
        String adminToken,
        List<String> trustedProxies
) {

    public FlowGuardSettings {
        adminToken = adminToken == null || adminToken.isBlank()
                ? null : adminToken.trim();
        trustedProxies = trustedProxies == null ? List.of() : List.copyOf(trustedProxies);
    }

    public static FlowGuardSettings defaults() {
        return new FlowGuardSettings(false, null, List.of());
    }

    public static FlowGuardSettings fromEnvironment(Environment environment) {
        if (environment == null) return defaults();
        Binder binder = Binder.get(environment);
        boolean allowRemoteAccess = binder
                .bind("apiscope.flow.allow-remote-access", Bindable.of(Boolean.class))
                .orElse(false);
        String adminToken = binder
                .bind("apiscope.admin-token", Bindable.of(String.class))
                .orElse(null);
        List<String> trustedProxies = binder
                .bind("apiscope.rate-limit.trusted-proxies", Bindable.listOf(String.class))
                .orElse(List.of());
        return new FlowGuardSettings(allowRemoteAccess, adminToken, trustedProxies);
    }

    @Override
    public String toString() {
        return "FlowGuardSettings[allowRemoteAccess=" + allowRemoteAccess
                + ", adminToken=" + (adminToken == null ? "unset" : "***")
                + ", trustedProxyCount=" + trustedProxies.size() + "]";
    }
}
