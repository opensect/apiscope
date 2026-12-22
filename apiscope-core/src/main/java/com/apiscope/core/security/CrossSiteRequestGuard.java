package com.apiscope.core.security;

import jakarta.servlet.http.HttpServletRequest;

import java.net.URI;
import java.util.List;
import java.util.Locale;

/**
 * CSRF / DNS-rebinding guard for APIScope POSTs. Loopback callers are
 * trusted by the protection policy, which is exactly what a malicious
 * website exploits: the victim's browser POSTs to
 * {@code http://localhost:8080/apiscope/api/...} from an evil origin
 * (or a rebound DNS name) and the request arrives from loopback.
 *
 * <p>Browsers always send {@code Origin} on POST and modern ones
 * also send {@code Sec-Fetch-Site}. A request is cross-site when an
 * {@code Origin} is present and is neither this app's own origin nor
 * an explicitly configured CORS origin
 * ({@code apiscope.cors.allowed-origins}, for a dev UI), or when
 * {@code Origin} is absent but {@code Sec-Fetch-Site} says
 * {@code cross-site}/{@code same-site}. Requests with neither header
 * (curl, server-to-server, tests) are not browser CSRF and pass, as
 * does the bundled same-origin UI. A valid admin-token header also
 * passes in the interceptor: a cross-site form cannot set custom
 * headers, so presenting the token is proof of intent.</p>
 */
public final class CrossSiteRequestGuard {

    private CrossSiteRequestGuard() {
    }

    public static boolean isCrossSite(HttpServletRequest request,
                                      List<String> allowedOrigins) {
        String origin = request.getHeader("Origin");
        if (origin != null && !origin.isBlank()) {
            return !isAllowedOrigin(request, origin.trim(),
                    allowedOrigins);
        }
        String fetchSite = request.getHeader("Sec-Fetch-Site");
        if (fetchSite == null || fetchSite.isBlank()) return false;
        return switch (fetchSite.trim().toLowerCase(Locale.ROOT)) {
            case "same-origin", "none" -> false;
            // cross-site, same-site (a sibling subdomain is still a
            // different origin), and anything unrecognised fail closed.
            default -> true;
        };
    }

    private static boolean isAllowedOrigin(HttpServletRequest request,
                                           String origin,
                                           List<String> allowedOrigins) {
        URI uri = parseOrigin(origin);
        if (uri == null) return false;
        if (allowedOrigins != null) {
            for (String allowed : allowedOrigins) {
                URI allowedUri = allowed == null ? null
                        : parseOrigin(allowed.trim());
                if (allowedUri != null && sameOrigin(uri, allowedUri)) {
                    return true;
                }
            }
        }
        // Same origin as this app: scheme, host and effective port
        // must all match the request as the server sees it.
        String scheme = request.getScheme();
        String host = request.getServerName();
        int port = request.getServerPort();
        return scheme != null && host != null
                && scheme.equalsIgnoreCase(uri.getScheme())
                && host.equalsIgnoreCase(uri.getHost())
                && port == effectivePort(uri);
    }

    private static boolean sameOrigin(URI first, URI second) {
        return first.getScheme().equalsIgnoreCase(second.getScheme())
                && first.getHost().equalsIgnoreCase(second.getHost())
                && effectivePort(first) == effectivePort(second);
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() != -1) return uri.getPort();
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    /** Strict origin parse: scheme://host[:port], nothing else. */
    private static URI parseOrigin(String origin) {
        if (origin.contains(" ") || origin.contains(",")) return null;
        try {
            URI uri = URI.create(origin);
            String scheme = uri.getScheme();
            boolean valid = ("http".equalsIgnoreCase(scheme)
                    || "https".equalsIgnoreCase(scheme))
                    && uri.getHost() != null
                    && uri.getUserInfo() == null
                    && uri.getRawQuery() == null
                    && uri.getRawFragment() == null
                    && (uri.getRawPath() == null
                            || uri.getRawPath().isEmpty()
                            || "/".equals(uri.getRawPath()))
                    && (uri.getPort() == -1
                            || (uri.getPort() > 0 && uri.getPort() <= 65535));
            return valid ? uri : null;
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
