package com.apiscope.core.security;

/**
 * The default-protection decision for one mutating/costly endpoint call.
 *
 * <p>A call is allowed when <em>any one</em> of these holds: the caller is on
 * loopback (this computer), a valid admin token was sent, a user is logged in
 * to the host app (Spring Security), or the group's explicit remote-access
 * opt-out is switched on. The opt-outs are scoped per group and never imply
 * each other.</p>
 */
public final class ProtectionPolicy {

    private ProtectionPolicy() {
    }

    public static boolean isAllowed(ProtectedEndpoints.Group group,
                                    ProtectionSettings settings,
                                    boolean loopbackCaller,
                                    boolean validAdminToken,
                                    boolean authenticatedUser) {
        return loopbackCaller
                || validAdminToken
                || authenticatedUser
                || settings.optOutEnabled(group);
    }

    /**
     * Plain-English denial message: what is protected, and every way to fix
     * it — call from localhost, set/send the admin token, log in, or switch
     * on the group's opt-out property (with the risk stated).
     */
    public static String denialMessage(ProtectedEndpoints.Group group) {
        return "This APIScope action is protected, so it was not run. It can only be "
                + "used from this computer (localhost), with a valid "
                + ProtectedEndpoints.ADMIN_TOKEN_HEADER + " header, or while logged in "
                + "to this app. To fix this: open APIScope on the computer running the "
                + "app, or set apiscope.admin-token and send it in the "
                + ProtectedEndpoints.ADMIN_TOKEN_HEADER + " header, or log in to the "
                + "app first. You can also set " + group.optOutProperty() + "=true to "
                + "allow remote use without those checks, but then anyone who can "
                + "reach this app could use it, so only do that behind your own "
                + "login or firewall.";
    }
}
