package com.apiscope.core.peers;

import com.apiscope.core.config.ApiScopeProperties;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Resolves the HTTP proxy for peer calls on restricted networks.
 *
 * <p>Precedence: explicit {@code apiscope.peer-proxy} property, then
 * the standard {@code HTTPS_PROXY}/{@code HTTP_PROXY} environment
 * variables (upper- or lowercase, chosen by peer scheme). Hosts in
 * {@code apiscope.peer-no-proxy} or {@code NO_PROXY} bypass the proxy
 * ({@code *} = all hosts, leading-dot entries match subdomains,
 * optional {@code :port}). With nothing configured, peer calls go
 * direct exactly as before — a JVM-wide proxy is never used, so the
 * peer token cannot transit a proxy configured for other traffic
 * unless the operator configured one for peers.</p>
 *
 * <p>Proxy URLs with credentials are rejected by configuration
 * validation (they could leak to the peer origin); use an
 * unauthenticated internal proxy or direct peer routes.</p>
 */
final class PeerProxy {

    private final String configuredProxy;
    private final List<String> configuredNoProxy;
    private final Map<String, String> environment;

    PeerProxy(String configuredProxy, List<String> configuredNoProxy,
              Map<String, String> environment) {
        this.configuredProxy = ApiScopeProperties.validProxyUrl(
                configuredProxy);
        this.configuredNoProxy = configuredNoProxy == null
                ? List.of() : configuredNoProxy;
        this.environment = environment == null ? Map.of() : environment;
    }

    static PeerProxy from(ApiScopeProperties properties) {
        return new PeerProxy(properties.peerProxy(),
                properties.peerNoProxy(), System.getenv());
    }

    /** Proxy for one peer URI; {@link Proxy#NO_PROXY} for direct. */
    Proxy forUri(URI uri) {
        if (bypasses(uri)) return Proxy.NO_PROXY;
        String proxyUrl = configuredProxy != null
                ? configuredProxy : environmentProxy(uri.getScheme());
        if (proxyUrl == null) return Proxy.NO_PROXY;
        URI proxy = URI.create(proxyUrl);
        int port = proxy.getPort() > 0 ? proxy.getPort()
                : "https".equalsIgnoreCase(proxy.getScheme()) ? 443 : 80;
        return new Proxy(Proxy.Type.HTTP,
                new InetSocketAddress(proxy.getHost(), port));
    }

    boolean usesProxy(URI uri) {
        return forUri(uri) != Proxy.NO_PROXY;
    }

    private String environmentProxy(String scheme) {
        String upper = "https".equalsIgnoreCase(scheme)
                ? "HTTPS_PROXY" : "HTTP_PROXY";
        String value = firstSet(environment.get(upper),
                environment.get(upper.toLowerCase(Locale.ROOT)));
        return ApiScopeProperties.validProxyUrl(value);
    }

    private boolean bypasses(URI uri) {
        String host = uri.getHost();
        if (host == null) return true;
        int port = uri.getPort() > 0 ? uri.getPort()
                : "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
        if (matchesAny(configuredNoProxy, host, port)) return true;
        String noProxy = firstSet(environment.get("NO_PROXY"),
                environment.get("no_proxy"));
        if (noProxy == null) return false;
        return matchesAny(List.of(noProxy.split(",")), host, port);
    }

    static boolean matchesAny(List<String> entries, String host, int port) {
        String normalizedHost = host.toLowerCase(Locale.ROOT);
        for (String raw : entries) {
            if (raw == null) continue;
            String entry = raw.trim().toLowerCase(Locale.ROOT);
            if (entry.isEmpty()) continue;
            if (entry.equals("*")) return true;
            int colon = entry.lastIndexOf(':');
            if (colon > 0 && entry.indexOf(':') == colon) {
                String entryPort = entry.substring(colon + 1);
                if (entryPort.chars().allMatch(Character::isDigit)) {
                    if (Integer.parseInt(entryPort) != port) continue;
                    entry = entry.substring(0, colon);
                }
            }
            if (entry.startsWith(".")) {
                if (normalizedHost.endsWith(entry)
                        || normalizedHost.equals(entry.substring(1))) {
                    return true;
                }
            } else if (normalizedHost.equals(entry)
                    || normalizedHost.endsWith("." + entry)) {
                return true;
            }
        }
        return false;
    }

    private static String firstSet(String first, String second) {
        if (first != null && !first.isBlank()) return first.trim();
        if (second != null && !second.isBlank()) return second.trim();
        return null;
    }
}
