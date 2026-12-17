package com.apiscope.core.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.UrlPathHelper;

/**
 * The decoded, normalised request path used for every APIScope path
 * decision (protection, security headers).
 *
 * <p>Spring routes on the <em>decoded lookup path</em> with semicolon
 * (matrix-variable) content removed, so matching the raw
 * {@code getRequestURI()} would let {@code POST
 * /apiscope/api/admin/%72eindex} or {@code .../reindex;foo} reach the
 * controller while evading an exact-match check. This helper derives the
 * same path Spring routes on: the handler-mapping lookup path when the
 * dispatcher has already computed it, otherwise the parsed request path,
 * otherwise {@link UrlPathHelper}'s lookup path (which decodes and strips
 * semicolon content). The result is additionally normalised (duplicate
 * slashes collapsed, semicolon content removed) so a variant can only ever
 * widen — never evade — a protection or header decision.</p>
 */
public final class RequestPaths {

    private RequestPaths() {
    }

    /** Decoded path within the application (context path removed). */
    public static String pathWithinApp(HttpServletRequest request) {
        if (request == null) return "";
        String path = null;
        try {
            Object lookup = request.getAttribute(
                    HandlerMapping.PATH_WITHIN_HANDLER_MAPPING_ATTRIBUTE);
            if (lookup instanceof String text && !text.isBlank()) {
                path = text;
            } else if (ServletRequestPathUtils.hasParsedRequestPath(request)) {
                path = ServletRequestPathUtils.getParsedRequestPath(request)
                        .pathWithinApplication().value();
            } else {
                path = UrlPathHelper.defaultInstance
                        .getLookupPathForRequest(request);
            }
        } catch (RuntimeException ex) {
            path = null;
        }
        if (path == null || path.isBlank()) {
            path = rawPathWithinApp(request);
        }
        return normalise(path);
    }

    /** Raw-URI fallback, used only when Spring's path parsing fails. */
    private static String rawPathWithinApp(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null) return "";
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty()
                && uri.startsWith(contextPath)) {
            return uri.substring(contextPath.length());
        }
        return uri;
    }

    /**
     * Normalises a path for matching: semicolon content removed from every
     * segment, duplicate slashes collapsed, leading slash ensured.
     */
    public static String normalise(String path) {
        if (path == null || path.isEmpty()) return "";
        StringBuilder out = new StringBuilder(path.length());
        for (String segment : path.split("/", -1)) {
            int semicolon = segment.indexOf(';');
            String clean = semicolon >= 0
                    ? segment.substring(0, semicolon) : segment;
            if (clean.isEmpty()) continue;
            out.append('/').append(clean);
        }
        if (out.isEmpty()) return "/";
        if (path.endsWith("/") && out.length() > 1) out.append('/');
        return out.toString();
    }
}
