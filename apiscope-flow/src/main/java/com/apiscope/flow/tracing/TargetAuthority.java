package com.apiscope.flow.tracing;

import java.net.URI;
import java.util.Locale;

/**
 * The {@code host:port} authority of an outbound call target, used as the
 * client-span target so the topology graph can tell services apart by
 * port as well as host. When the URI carries no explicit port, the
 * scheme's default port applies (80 for http, 443 for https), so
 * {@code https://billing/api} and {@code https://billing:443/api} are
 * the same target. Only host and port are ever taken from the URI —
 * paths, queries, and user info never reach a span.
 */
public final class TargetAuthority {

    /** A parsed authority; {@code port} is null when none was present. */
    public record HostPort(String host, Integer port) {}

    private TargetAuthority() {
    }

    /** {@code host:port} for a URI, or null when it has no host. */
    public static String of(URI uri) {
        if (uri == null) return null;
        String host = uri.getHost();
        if (host == null || host.isBlank()) return null;
        int port = uri.getPort() >= 0 ? uri.getPort() : defaultPort(uri.getScheme());
        String displayHost = host.contains(":") && !host.startsWith("[")
                ? "[" + host + "]" : host;
        return port > 0 ? displayHost + ":" + port : displayHost;
    }

    /** Splits an authority produced by {@link #of} (or a bare host). */
    public static HostPort parse(String authority) {
        if (authority == null || authority.isBlank()) return new HostPort(null, null);
        String value = authority.trim();
        if (value.startsWith("[")) {
            int close = value.indexOf(']');
            if (close > 0) {
                String host = value.substring(1, close);
                String rest = value.substring(close + 1);
                return new HostPort(host, rest.startsWith(":")
                        ? parsePort(rest.substring(1)) : null);
            }
            return new HostPort(value, null);
        }
        int colon = value.lastIndexOf(':');
        if (colon > 0 && value.indexOf(':') == colon) {
            Integer port = parsePort(value.substring(colon + 1));
            if (port != null) return new HostPort(value.substring(0, colon), port);
        }
        return new HostPort(value, null);
    }

    /** Case-insensitive comparison key for an authority string. */
    static String normalize(String authority) {
        return authority == null ? null : authority.toLowerCase(Locale.ROOT);
    }

    private static Integer parsePort(String text) {
        try {
            int port = Integer.parseInt(text);
            return port > 0 && port <= 65535 ? port : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static int defaultPort(String scheme) {
        if (scheme == null) return -1;
        return switch (scheme.toLowerCase(Locale.ROOT)) {
            case "http", "ws" -> 80;
            case "https", "wss" -> 443;
            default -> -1;
        };
    }
}
