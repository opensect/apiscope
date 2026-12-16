package com.apiscope.core.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.HandlerInterceptor;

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
 * <p>Denials are HTTP 403 with a JSON {@code {"error": "..."}} body naming
 * the fix. The admin token value is never logged or returned.</p>
 */
public class ProtectedEndpointInterceptor implements HandlerInterceptor {

    private static final Logger log =
            LoggerFactory.getLogger(ProtectedEndpointInterceptor.class);

    private final ProtectionSettings settings;
    private final ClientIpResolver clientIpResolver;
    private final AdminTokenChecker adminTokenChecker;
    private final AuthenticatedUserDetector authenticatedUserDetector;

    public ProtectedEndpointInterceptor(ProtectionSettings settings) {
        this(settings, AuthenticatedUserDetector.springSecurity());
    }

    /** Seam for tests: inject a fake authenticated-user detector. */
    public ProtectedEndpointInterceptor(ProtectionSettings settings,
                                        AuthenticatedUserDetector authenticatedUserDetector) {
        this.settings = settings;
        this.clientIpResolver = new ClientIpResolver(settings.trustedProxies());
        this.adminTokenChecker = new AdminTokenChecker(settings.adminToken());
        this.authenticatedUserDetector = authenticatedUserDetector;
    }

    @Override
    public boolean preHandle(HttpServletRequest request,
                             HttpServletResponse response,
                             Object handler) throws Exception {
        Optional<ProtectedEndpoints.Group> group =
                ProtectedEndpoints.groupFor(request.getMethod(), pathWithinApp(request));
        if (group.isEmpty()) return true;

        boolean allowed = ProtectionPolicy.isAllowed(
                group.get(),
                settings,
                clientIpResolver.isLoopbackClient(request),
                adminTokenChecker.matches(
                        request.getHeader(ProtectedEndpoints.ADMIN_TOKEN_HEADER)),
                authenticatedUserDetector.isAuthenticatedUser());
        if (allowed) return true;

        log.warn("[APIScope] Blocked protected {} {} from a remote, unauthenticated "
                        + "caller (no valid {} header).",
                request.getMethod(), pathWithinApp(request),
                ProtectedEndpoints.ADMIN_TOKEN_HEADER);
        response.setStatus(HttpStatus.FORBIDDEN.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"error\":\""
                + escapeJson(ProtectionPolicy.denialMessage(group.get())) + "\"}");
        return false;
    }

    /** Request path without the servlet context path, so a host app deployed
     *  under e.g. {@code /myapp} is still matched against the endpoint paths. */
    private static String pathWithinApp(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null) return "";
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty()
                && uri.startsWith(contextPath)) {
            return uri.substring(contextPath.length());
        }
        return uri;
    }

    private static String escapeJson(String text) {
        StringBuilder escaped = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> escaped.append("\\\"");
                case '\\' -> escaped.append("\\\\");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if (c < 0x20) {
                        escaped.append(String.format("\\u%04x", (int) c));
                    } else {
                        escaped.append(c);
                    }
                }
            }
        }
        return escaped.toString();
    }
}
