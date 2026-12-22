package com.apiscope.core.security;

import com.apiscope.core.config.JsonEscapes;
import com.apiscope.core.peers.PeerEndpointClient;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.IOException;
import java.util.Optional;

/**
 * Central enforcement of the default protection for the four
 * mutating/costly endpoints ({@link ProtectedEndpoints}), including the flow
 * module's execute controllers when they run in the same app. Registered by
 * {@link com.apiscope.core.config.ApiScopeMvcConfigurer} ahead of the
 * rate-limit interceptor, so a denied call does not consume rate budget.
 * The flow module additionally guards its execute endpoints itself, so they
 * stay protected even if this interceptor is absent.
 *
 * <p>Paths are matched on the decoded lookup path Spring routes on
 * ({@link RequestPaths}), never the raw URI, so encoded or
 * semicolon-suffixed variants cannot slip past.</p>
 *
 * <p>It also verifies the peer token on {@code GET
 * /apiscope/api/endpoints} when one is configured
 * ({@code apiscope.peer-token}): peer services already send it, so a
 * remote caller without a valid peer token, admin token or login is
 * refused, while loopback callers (the local UI) are unaffected. With no
 * peer token configured the endpoint keeps its existing behaviour.</p>
 *
 * <p>Denials are HTTP 403 with a JSON {@code {"error": "...", "kind":
 * "..."}} body naming the fix. Token values are never logged or
 * returned.</p>
 *
 * <p>It also rejects cross-site browser POSTs to the whole
 * {@code /apiscope/api/**} surface ({@link CrossSiteRequestGuard}):
 * loopback trust would otherwise let any website the operator visits
 * drive the protected endpoints via CSRF/DNS rebinding.</p>
 */
public class ProtectedEndpointInterceptor implements HandlerInterceptor {

    private static final Logger log =
            LoggerFactory.getLogger(ProtectedEndpointInterceptor.class);

    private final ProtectionSettings settings;
    private final ClientIpResolver clientIpResolver;
    private final AdminTokenChecker adminTokenChecker;
    private final AdminTokenChecker peerTokenChecker;
    private final AuthenticatedUserDetector authenticatedUserDetector;
    /** Denial warnings: one per minute, rest counted (no log flood). */
    private final DenialLogThrottle denialLog = new DenialLogThrottle();

    public ProtectedEndpointInterceptor(ProtectionSettings settings) {
        this(settings, AuthenticatedUserDetector.springSecurity());
    }

    /** Seam for tests: inject a fake authenticated-user detector. */
    public ProtectedEndpointInterceptor(ProtectionSettings settings,
                                        AuthenticatedUserDetector authenticatedUserDetector) {
        this.settings = settings;
        this.clientIpResolver = new ClientIpResolver(settings.trustedProxies());
        this.adminTokenChecker = new AdminTokenChecker(settings.adminToken());
        this.peerTokenChecker = new AdminTokenChecker(settings.peerToken());
        this.authenticatedUserDetector = authenticatedUserDetector;
    }

    @Override
    public boolean preHandle(HttpServletRequest request,
                             HttpServletResponse response,
                             Object handler) throws Exception {
        String path = RequestPaths.pathWithinApp(request);
        if ("POST".equalsIgnoreCase(request.getMethod())
                && path.startsWith("/apiscope/api/")
                && CrossSiteRequestGuard.isCrossSite(request,
                        settings.allowedOrigins())
                && !adminTokenChecker.matches(request.getHeader(
                        ProtectedEndpoints.ADMIN_TOKEN_HEADER))) {
            // CSRF/DNS-rebinding: a browser POST from another origin
            // arrives from loopback and would pass the policy below.
            long suppressed = denialLog.acquire();
            if (suppressed >= 0) {
                log.warn("[APIScope] Blocked cross-site POST {} (browser "
                        + "Origin/Sec-Fetch-Site did not match this app).{}",
                        path, DenialLogThrottle.suppressedSuffix(suppressed));
            }
            deny(response, "This APIScope action was blocked because "
                    + "the request came from a different website "
                    + "(cross-site POST). Open APIScope from this app's "
                    + "own address, or send a valid "
                    + ProtectedEndpoints.ADMIN_TOKEN_HEADER
                    + " header from your own client.",
                    "cross-site-request");
            return false;
        }
        Optional<ProtectedEndpoints.Group> group =
                ProtectedEndpoints.groupFor(request.getMethod(), path);
        if (group.isPresent()) {
            return checkProtected(request, response, group.get(), path);
        }
        if (isEndpointsRead(request, path) && settings.peerTokenConfigured()) {
            return checkEndpointsRead(request, response, path);
        }
        return true;
    }

    private boolean checkProtected(HttpServletRequest request,
                                   HttpServletResponse response,
                                   ProtectedEndpoints.Group group,
                                   String path) throws IOException {
        boolean allowed = ProtectionPolicy.isAllowed(
                group,
                settings,
                clientIpResolver.isLoopbackClient(request),
                adminTokenChecker.matches(
                        request.getHeader(ProtectedEndpoints.ADMIN_TOKEN_HEADER)),
                authenticatedUserDetector.isAuthenticatedUser());
        if (allowed) return true;

        long suppressed = denialLog.acquire();
        if (suppressed >= 0) {
            log.warn("[APIScope] Blocked protected {} {} from a remote, "
                            + "unauthenticated caller (no valid {} header).{}",
                    request.getMethod(), path,
                    ProtectedEndpoints.ADMIN_TOKEN_HEADER,
                    DenialLogThrottle.suppressedSuffix(suppressed));
        }
        deny(response, ProtectionPolicy.denialMessage(group), "forbidden");
        return false;
    }

    /** GET/HEAD of the endpoint list (HEAD is served by the GET handler). */
    private boolean isEndpointsRead(HttpServletRequest request, String path) {
        String method = request.getMethod();
        if (!"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method)) {
            return false;
        }
        String normalised = path.length() > 1 && path.endsWith("/")
                ? path.substring(0, path.length() - 1) : path;
        return ProtectedEndpoints.ENDPOINTS_PATH.equals(normalised);
    }

    private boolean checkEndpointsRead(HttpServletRequest request,
                                       HttpServletResponse response,
                                       String path) throws IOException {
        boolean allowed = clientIpResolver.isLoopbackClient(request)
                || peerTokenChecker.matches(
                        request.getHeader(PeerEndpointClient.PEER_TOKEN_HEADER))
                || adminTokenChecker.matches(
                        request.getHeader(ProtectedEndpoints.ADMIN_TOKEN_HEADER))
                || authenticatedUserDetector.isAuthenticatedUser();
        if (allowed) return true;

        long suppressed = denialLog.acquire();
        if (suppressed >= 0) {
            log.warn("[APIScope] Blocked remote {} {} without a valid {} "
                            + "header (a peer token is configured).{}",
                    request.getMethod(), path,
                    PeerEndpointClient.PEER_TOKEN_HEADER,
                    DenialLogThrottle.suppressedSuffix(suppressed));
        }
        deny(response, "This APIScope endpoint list is protected because a peer "
                + "token is configured, so it was not returned. Call it from this "
                + "computer (localhost), send the configured token in the "
                + PeerEndpointClient.PEER_TOKEN_HEADER + " header (peer services "
                + "do this automatically), send a valid "
                + ProtectedEndpoints.ADMIN_TOKEN_HEADER + " header, or log in to "
                + "this app first.", "forbidden");
        return false;
    }

    private void deny(HttpServletResponse response, String message,
                      String kind) throws IOException {
        response.setStatus(HttpStatus.FORBIDDEN.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(
                "{\"error\":\"" + JsonEscapes.escape(message)
                        + "\",\"kind\":\"" + JsonEscapes.escape(kind)
                        + "\"}");
    }
}
