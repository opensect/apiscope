package com.apiscope.core.security;

import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;

/**
 * Startup warning for a genuinely unprotected setup — the one obvious place
 * this is decided, called once from
 * {@link com.apiscope.core.config.ApiScopeMvcConfigurer}.
 *
 * <p>The default state (both opt-outs off) is protected and stays silent,
 * with or without an admin token: remote callers then need loopback, the
 * token, or a login. A warning is emitted whenever an opt-out is switched
 * on — an admin token does not restore protection while an opt-out is on,
 * because the policy allows a call when <em>any</em> check passes. The
 * warning names the exact property and the endpoints it opens; the other
 * group's opt-out is unaffected and is not mentioned as opened.</p>
 */
public final class ProtectionStartupWarnings {

    private ProtectionStartupWarnings() {
    }

    /** Warning messages for this configuration; empty when protected. */
    public static List<String> messages(ProtectionSettings settings) {
        // An opt-out opens its group to everyone who can reach the app.
        // Setting an admin token does NOT restore protection while an
        // opt-out is on (the policy is "any one of loopback, token, login,
        // opt-out"), so warn whenever an opt-out is on, token or not.
        List<String> warnings = new ArrayList<>();
        if (settings.allowRemoteAdmin()) {
            warnings.add("[APIScope] SECURITY: apiscope.security.allow-remote-admin=true "
                    + "— anyone who can reach this app can trigger POST "
                    + ProtectedEndpoints.REINDEX_PATH
                    + " and POST " + ProtectedEndpoints.MOCK_DATA_PATH
                    + " without logging in"
                    + (settings.adminTokenConfigured()
                            ? ", even though apiscope.admin-token is set (the opt-out "
                                    + "bypasses the token check)"
                            : "")
                    + ". Remove the allow-remote-admin opt-out to restore the "
                    + "default protection (localhost, admin token, or login).");
        }
        if (settings.allowRemoteAccess()) {
            warnings.add("[APIScope] SECURITY: apiscope.flow.allow-remote-access=true "
                    + "— anyone who can reach this app can run POST "
                    + ProtectedEndpoints.TESTING_EXECUTE_PATH
                    + " and POST " + ProtectedEndpoints.FLOW_EXECUTE_PATH
                    + " without logging in, which makes the server send real requests "
                    + "to itself"
                    + (settings.adminTokenConfigured()
                            ? ", even though apiscope.admin-token is set (the opt-out "
                                    + "bypasses the token check)"
                            : "")
                    + ". Remove the allow-remote-access opt-out to restore the "
                    + "default protection (localhost, admin token, or login).");
        }
        return List.copyOf(warnings);
    }

    public static void logWarnings(Logger log, ProtectionSettings settings) {
        messages(settings).forEach(log::warn);
    }
}
