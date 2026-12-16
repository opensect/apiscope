package com.apiscope.core.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Security headers for APIScope's own UI and API responses only. Requests
 * outside {@code /apiscope/**} (and the legacy {@code /agentic-docs} UI
 * alias) pass through untouched, so host app responses are never changed.
 *
 * <p>The CSP is tight and self-only: the bundled React UI loads no external
 * scripts, styles, fonts or images (system font stack, compiled Tailwind
 * stylesheet), so no {@code 'unsafe-inline'} is needed. One visible effect:
 * external images in AI-chat markdown will not load. Headers are set before
 * the chain runs and only when absent, so a host security setup that
 * already sets them wins, and SSE streams keep working. HSTS is
 * deliberately not set — it is host-wide once received and belongs to the
 * host app. {@code Referrer-Policy: no-referrer} because this is an
 * embedded developer tool whose URLs can contain endpoint paths.</p>
 */
@Component
public class ApiScopeSecurityHeadersFilter extends OncePerRequestFilter {

    static final String CONTENT_SECURITY_POLICY =
            "default-src 'self'; script-src 'self'; style-src 'self'; "
                    + "img-src 'self' data:; font-src 'self'; connect-src 'self'; "
                    + "object-src 'none'; frame-ancestors 'none'; "
                    + "base-uri 'self'; form-action 'self'";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain)
            throws ServletException, IOException {
        String path = pathWithinApp(request);
        if (isApiScopePath(path)) {
            setIfAbsent(response, "Content-Security-Policy", CONTENT_SECURITY_POLICY);
            setIfAbsent(response, "X-Content-Type-Options", "nosniff");
            setIfAbsent(response, "X-Frame-Options", "DENY");
            setIfAbsent(response, "Referrer-Policy", "no-referrer");
            setIfAbsent(response, "Permissions-Policy",
                    "camera=(), microphone=(), geolocation=()");
            if (path.startsWith("/apiscope/api/")) {
                // API responses can contain endpoint metadata and generated
                // values; never let a browser or proxy cache them.
                response.setHeader("Cache-Control", "no-store");
            }
        }
        filterChain.doFilter(request, response);
    }

    private boolean isApiScopePath(String path) {
        return path.equals("/apiscope") || path.startsWith("/apiscope/")
                || path.equals("/agentic-docs") || path.startsWith("/agentic-docs/");
    }

    private String pathWithinApp(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (uri == null) return "";
        if (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
            return uri.substring(contextPath.length());
        }
        return uri;
    }

    private void setIfAbsent(HttpServletResponse response, String name, String value) {
        if (response.getHeader(name) == null) {
            response.setHeader(name, value);
        }
    }
}
