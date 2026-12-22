package com.apiscope.core.security;

import com.apiscope.core.config.ApiScopeProperties;

import java.util.List;

/**
 * The protection inputs, gathered in one place: the optional admin token, the
 * two independent remote-access opt-outs, and the trusted-proxy list used to
 * resolve the client IP. {@code allowRemoteAccess} comes from
 * {@code apiscope.flow.allow-remote-access} (bound by the flow module, read
 * here as a plain value so the central interceptor can enforce the execute
 * group too); the rest comes from {@link ApiScopeProperties}. The token is
 * never logged or returned — {@link #toString()} masks it.
 */
public record ProtectionSettings(
        String adminToken,
        boolean allowRemoteAdmin,
        boolean allowRemoteAccess,
        List<String> trustedProxies,
        String peerToken,
        List<String> allowedOrigins
) {

    public ProtectionSettings {
        adminToken = adminToken == null || adminToken.isBlank()
                ? null : adminToken.trim();
        peerToken = peerToken == null || peerToken.isBlank()
                ? null : peerToken.trim();
        trustedProxies = trustedProxies == null ? List.of() : List.copyOf(trustedProxies);
        allowedOrigins = allowedOrigins == null ? List.of()
                : allowedOrigins.stream()
                        .filter(origin -> origin != null
                                && !origin.isBlank()
                                && !"*".equals(origin.trim()))
                        .map(String::trim)
                        .toList();
    }

    /** Compatibility constructor predating the peer-token check. */
    public ProtectionSettings(String adminToken, boolean allowRemoteAdmin,
                              boolean allowRemoteAccess,
                              List<String> trustedProxies) {
        this(adminToken, allowRemoteAdmin, allowRemoteAccess, trustedProxies,
                null, List.of());
    }

    /** Compatibility constructor predating the cross-site guard. */
    public ProtectionSettings(String adminToken, boolean allowRemoteAdmin,
                              boolean allowRemoteAccess,
                              List<String> trustedProxies,
                              String peerToken) {
        this(adminToken, allowRemoteAdmin, allowRemoteAccess, trustedProxies,
                peerToken, List.of());
    }

    public static ProtectionSettings from(ApiScopeProperties properties,
                                          boolean allowRemoteAccess) {
        return new ProtectionSettings(
                properties.adminToken(),
                properties.security().allowRemoteAdmin(),
                allowRemoteAccess,
                properties.rateLimit().trustedProxies(),
                properties.effectivePeerToken(),
                properties.cors().allowedOrigins());
    }

    public boolean peerTokenConfigured() {
        return peerToken != null;
    }

    public boolean adminTokenConfigured() {
        return adminToken != null;
    }

    /** Whether the explicit opt-out for this group is switched on. */
    public boolean optOutEnabled(ProtectedEndpoints.Group group) {
        return switch (group) {
            case ADMIN -> allowRemoteAdmin;
            case EXECUTE -> allowRemoteAccess;
        };
    }

    @Override
    public String toString() {
        return "ProtectionSettings[adminToken=" + (adminToken == null ? "unset" : "***")
                + ", allowRemoteAdmin=" + allowRemoteAdmin
                + ", allowRemoteAccess=" + allowRemoteAccess
                + ", peerToken=" + (peerToken == null ? "unset" : "***")
                + ", trustedProxyCount=" + trustedProxies.size()
                + ", allowedOriginCount=" + allowedOrigins.size() + "]";
    }
}
