package com.apiscope.flow.guard;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

/**
 * Default protection for the flow module's mutating execute endpoints
 * ({@code POST /apiscope/api/flow/execute} and
 * {@code POST /apiscope/api/testing/execute}), which make the server send
 * real requests to itself.
 *
 * <p>A caller is allowed when <em>any one</em> of these holds: loopback
 * (this computer), a valid {@code X-ApiScope-Admin-Token} header (only when
 * {@code apiscope.admin-token} is configured, constant-time compared), a
 * logged-in Spring Security user (detected reflectively), or the explicit
 * opt-out {@code apiscope.flow.allow-remote-access=true}. That opt-out opens
 * only these execute endpoints — it does not unprotect reindex/mock-data,
 * whose opt-out is {@code apiscope.security.allow-remote-admin}.</p>
 *
 * <p>This guard is defence-in-depth alongside the core module's central
 * protection interceptor: execute stays protected even when the core
 * interceptor is absent. Read-only trace/span endpoints deliberately keep
 * using {@link LoopbackAccessGuard} instead, so this guard never broadens
 * trace-read access. The token value is never logged or returned.</p>
 */
public class MutatingAccessGuard {

    private static final Logger log = LoggerFactory.getLogger(MutatingAccessGuard.class);

    /** Header carrying the optional admin token. */
    public static final String ADMIN_TOKEN_HEADER = "X-ApiScope-Admin-Token";

    private final String featureName;
    private final FlowGuardSettings settings;
    private final FlowClientIpResolver clientIpResolver;
    private final FlowAuthenticatedUserDetector authenticatedUserDetector;
    /** Denial warnings: one per minute, rest counted (no log flood). */
    private final DenialLogThrottle denialLog = new DenialLogThrottle();

    public MutatingAccessGuard(String featureName, FlowGuardSettings settings) {
        this(featureName, settings, FlowAuthenticatedUserDetector.springSecurity());
    }

    public MutatingAccessGuard(String featureName, boolean allowRemoteAccess,
                               String adminToken, List<String> trustedProxies) {
        this(featureName,
                new FlowGuardSettings(allowRemoteAccess, adminToken, trustedProxies));
    }

    /** Seam for tests: inject a fake authenticated-user detector. */
    public MutatingAccessGuard(String featureName, FlowGuardSettings settings,
                               FlowAuthenticatedUserDetector authenticatedUserDetector) {
        this.featureName = featureName;
        this.settings = settings;
        this.clientIpResolver = new FlowClientIpResolver(settings.trustedProxies());
        this.authenticatedUserDetector = authenticatedUserDetector;
    }

    /** Guard built from the host app's {@code apiscope.*} properties. */
    public static MutatingAccessGuard fromEnvironment(Environment environment,
                                                      String featureName) {
        return new MutatingAccessGuard(
                featureName, FlowGuardSettings.fromEnvironment(environment));
    }

    public boolean isCallerAllowed(HttpServletRequest httpRequest) {
        if (settings.allowRemoteAccess()) return true;
        if (httpRequest == null) return false;
        if (clientIpResolver.isLoopbackClient(httpRequest)) return true;
        if (adminTokenMatches(httpRequest.getHeader(ADMIN_TOKEN_HEADER))) return true;
        if (authenticatedUserDetector.isAuthenticatedUser()) return true;
        long suppressed = denialLog.acquire();
        if (suppressed >= 0) {
            log.warn("{}: rejected remote, unauthenticated caller {}{}",
                    featureName, httpRequest.getRemoteAddr(),
                    DenialLogThrottle.suppressedSuffix(suppressed));
        }
        return false;
    }

    private boolean adminTokenMatches(String providedToken) {
        String configured = settings.adminToken();
        if (configured == null || providedToken == null) return false;
        return MessageDigest.isEqual(
                configured.getBytes(StandardCharsets.UTF_8),
                providedToken.getBytes(StandardCharsets.UTF_8));
    }

    /** Plain-English rejection message naming every fix and the opt-out. */
    public String rejectionMessage() {
        return featureName + " is protected, so it was not run. It can only be "
                + "used from this computer (localhost), with a valid "
                + ADMIN_TOKEN_HEADER + " header, or while logged in to this app. "
                + "To fix this: open APIScope on the computer running the app, or "
                + "set apiscope.admin-token and send it in the " + ADMIN_TOKEN_HEADER
                + " header, or log in to the app first. You can also set "
                + "apiscope.flow.allow-remote-access=true to allow remote use "
                + "without those checks, but then anyone who can reach this app "
                + "could use it, so only do that behind your own login or firewall.";
    }
}
