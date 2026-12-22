package com.apiscope.core.aiservice;

import org.slf4j.Logger;

import java.net.URI;
import java.util.Locale;

/**
 * The one validation rule for an external AI-service base URL, shared
 * by the embedded manager and the static endpoint provider (they used
 * to each carry a copy). A base URL must be http(s) with a host and
 * must not carry userinfo, a query or a fragment: userinfo would put
 * a password in configuration and logs, and a query/fragment would
 * corrupt every request path built on top of it. A path prefix
 * ({@code http://host/apiscope-ai}) is allowed.
 */
public final class AiServiceBaseUrl {

    private AiServiceBaseUrl() {
    }

    /** Parsed base URI, or null when the value is not usable. */
    public static URI parse(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) return null;
        try {
            URI uri = URI.create(baseUrl.trim());
            String scheme = uri.getScheme();
            boolean valid = ("http".equalsIgnoreCase(scheme)
                    || "https".equalsIgnoreCase(scheme))
                    && uri.getHost() != null
                    && uri.getUserInfo() == null
                    && uri.getRawQuery() == null
                    && uri.getRawFragment() == null
                    && (uri.getPort() == -1
                            || (uri.getPort() > 0 && uri.getPort() <= 65535));
            return valid ? uri : null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    public static boolean isLoopback(URI uri) {
        String host = uri == null || uri.getHost() == null ? ""
                : uri.getHost().toLowerCase(Locale.ROOT);
        return host.equals("localhost") || host.endsWith(".localhost")
                || host.startsWith("127.") || host.equals("::1")
                || host.equals("[::1]");
    }

    /**
     * Plain-English warning when the token and forwarded provider keys
     * would travel over cleartext HTTP to another machine. The URL
     * itself is never logged.
     */
    public static void warnIfCleartextRemote(Logger log, URI uri) {
        if (uri != null && "http".equalsIgnoreCase(uri.getScheme())
                && !isLoopback(uri)) {
            log.warn("[APIScope] apiscope.ai-service.base-url uses plain "
                    + "http to a non-localhost address, so the AI service "
                    + "token and any provider API keys entered in the UI "
                    + "would travel unencrypted. Use https, or run the AI "
                    + "service on this computer, unless this network is "
                    + "fully trusted.");
        }
    }
}
