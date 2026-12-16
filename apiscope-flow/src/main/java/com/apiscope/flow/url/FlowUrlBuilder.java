package com.apiscope.flow.url;

import com.apiscope.flow.model.FlowRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.boot.web.context.WebServerInitializedEvent;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import jakarta.servlet.ServletContext;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Builds the target {@link URI} for a {@link FlowRequest} from validated
 * components — scheme, host, port and path are never concatenated from raw
 * user input. Extracted from {@code FlowExecutorService} (SRP).
 *
 * <p>SSRF hardening: the host is always this application's own loopback /
 * configured bind address and the port is the running server's port. The
 * user-supplied path must start with a single {@code /} and must not contain
 * {@code @}, {@code //}, backslashes, {@code ?}, {@code #} or control
 * characters, so a path such as {@code @169.254.169.254/latest/meta-data/}
 * cannot turn the authority into userinfo and redirect the request to another
 * host. Path-parameter values are percent-encoded as a single path segment in
 * one left-to-right pass, so values containing {@code / ? #} spaces,
 * {@code %} or {@code {token}} text can neither alter the URL structure nor
 * be re-substituted. Unresolved {@code {param}} tokens fail fast with
 * {@link IllegalArgumentException} (mapped to HTTP 400 by the controller)
 * instead of failing late during URI expansion.
 *
 * <p>Server coordinates are derived from the running web server where
 * possible: the actual port (correct even for {@code server.port=0}) and
 * servlet context path come from {@link WebServerInitializedEvent}; scheme
 * comes from {@code server.ssl.*} and the host from {@code server.address}
 * (loopback unless a specific bind address is configured). Management-server
 * events are ignored so a separate management port is never targeted.
 */
@Component
public class FlowUrlBuilder implements ApplicationListener<WebServerInitializedEvent> {

    private static final Logger log = LoggerFactory.getLogger(FlowUrlBuilder.class);

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    private final Environment environment;

    /** Actual bound port from the web-server event; -1 until it fires. */
    private volatile int actualPort = -1;

    /** Actual servlet context path from the web-server event; null until it fires. */
    private volatile String actualContextPath = null;

    public FlowUrlBuilder(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void onApplicationEvent(WebServerInitializedEvent event) {
        try {
            WebServerApplicationContext context = event.getApplicationContext();
            if (context != null && "management".equals(context.getServerNamespace())) {
                return; // never target the management server
            }
            actualPort = event.getWebServer().getPort();
            if (context instanceof ServletWebServerApplicationContext servletContext) {
                ServletContext servlet = servletContext.getServletContext();
                if (servlet != null) {
                    actualContextPath = servlet.getContextPath();
                }
            }
            log.debug("Flow URL builder: web server on port {}, context path '{}'",
                    actualPort, actualContextPath);
        } catch (Throwable t) {
            // A tracing component must never break application startup; the
            // configured-property fallbacks below still apply.
            log.warn("Flow URL builder: failed to capture web-server coordinates: {}", t.toString());
        }
    }

    /**
     * Validate the request path/parameters and build the fully-qualified
     * target URI, e.g.
     * {@code http://127.0.0.1:8080/api/v1/analytics/revenue?fromDate=2026-01-01}.
     *
     * @throws IllegalArgumentException if the path or a path parameter is
     *                                  missing/invalid (caller maps this to HTTP 400)
     * @throws IllegalStateException    if the running server's coordinates
     *                                  cannot be determined yet
     */
    public URI build(FlowRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("request is required");
        }
        String encodedPath = expandPath(request.path(), request.pathParams());
        String contextPath = encodedContextPath();
        // Scanned endpoint paths already include the context path (that is
        // the path clients call); do not prepend it twice.
        if (!contextPath.isEmpty() && encodedPath.startsWith(contextPath + "/")) {
            encodedPath = encodedPath.substring(contextPath.length());
        }
        String query = encodedQuery(request.queryParams());

        String scheme = scheme();
        String host = host();
        int port = port();

        StringBuilder uri = new StringBuilder();
        uri.append(scheme).append("://").append(hostForUri(host)).append(':').append(port);
        uri.append(contextPath).append(encodedPath);
        if (!query.isEmpty()) {
            uri.append('?').append(query);
        }

        URI result = URI.create(uri.toString());
        // Defence in depth: the parsed URI must still point exactly where the
        // validated components say it should.
        if (!scheme.equals(result.getScheme())
                || result.getHost() == null
                || !host.equalsIgnoreCase(stripBrackets(result.getHost()))
                || result.getPort() != port
                || result.getUserInfo() != null) {
            throw new IllegalStateException("Flow target URI failed component verification");
        }
        return result;
    }

    // ── Server coordinates ────────────────────────────────────────────────────

    private String scheme() {
        Boolean sslEnabled = environment.getProperty("server.ssl.enabled", Boolean.class);
        if (sslEnabled != null) {
            return sslEnabled ? "https" : "http";
        }
        // Spring Boot enables SSL when a key store / certificate is configured
        // even without an explicit server.ssl.enabled=true.
        boolean sslConfigured = environment.getProperty("server.ssl.key-store") != null
                || environment.getProperty("server.ssl.certificate") != null;
        return sslConfigured ? "https" : "http";
    }

    private int port() {
        int port = actualPort;
        if (port > 0) return port;
        Integer configured = environment.getProperty("server.port", Integer.class, 8080);
        if (configured == null || configured <= 0) {
            // server.port=0 (random port) but the web-server event has not
            // been captured yet — there is no correct port to guess.
            throw new IllegalStateException(
                    "Flow: actual server port is not known yet (server.port=0 before web server start)");
        }
        return configured;
    }

    /**
     * Host to connect to: loopback, unless the server is bound to one specific
     * address (in which case loopback would not reach it and that configured
     * address — operator configuration, never user input — is used).
     */
    private String host() {
        String address = environment.getProperty("server.address");
        if (address == null || address.isBlank()) return "127.0.0.1";
        String host = stripBrackets(address.trim());
        if (host.equals("0.0.0.0") || host.equals("::") || host.equals("*")) {
            return "127.0.0.1"; // wildcard bind: loopback reaches it
        }
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '-' || c == '_' || c == ':';
            if (!ok) {
                throw new IllegalStateException("Flow: unsupported server.address value");
            }
        }
        return host;
    }

    private String encodedContextPath() {
        String contextPath = actualContextPath;
        if (contextPath == null) {
            contextPath = environment.getProperty("server.servlet.context-path", "");
        }
        if (contextPath == null) return "";
        String normalized = contextPath.trim();
        if (normalized.isEmpty() || normalized.equals("/")) return "";
        if (!normalized.startsWith("/")) normalized = "/" + normalized;
        while (normalized.length() > 1 && normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        validatePathSyntax(normalized, "server context path");
        StringBuilder out = new StringBuilder();
        encodeLiteral(normalized, out);
        return out.toString();
    }

    // ── Path validation + single-pass expansion ───────────────────────────────

    private String expandPath(String path, Map<String, String> pathParams) {
        validatePathSyntax(path, "path");

        StringBuilder out = new StringBuilder(path.length());
        int i = 0;
        while (i < path.length()) {
            char c = path.charAt(i);
            if (c == '{') {
                int close = path.indexOf('}', i + 1);
                if (close < 0) {
                    throw new IllegalArgumentException("Unresolved path parameter in path: " + path);
                }
                String name = path.substring(i + 1, close);
                validateParamName(name, path);
                String value = pathParams != null ? pathParams.get(name) : null;
                if (value == null || value.isBlank()) {
                    throw new IllegalArgumentException("Missing path parameter: " + name);
                }
                // Encoded as one segment and appended directly: the value can
                // never introduce '/', '?', '#', '@' or another {token}.
                encodeSegmentValue(value, out);
                i = close + 1;
            } else if (c == '}') {
                throw new IllegalArgumentException("Unmatched '}' in path: " + path);
            } else {
                int nextBrace = path.indexOf('{', i);
                int end = nextBrace < 0 ? path.length() : nextBrace;
                String literal = path.substring(i, end);
                if (literal.indexOf('}') >= 0) {
                    throw new IllegalArgumentException("Unmatched '}' in path: " + path);
                }
                encodeLiteral(literal, out);
                i = end;
            }
        }
        return out.toString();
    }

    /**
     * Reject anything that could escape the validated authority or smuggle a
     * query/fragment: the path must start with a single '/', and must not
     * contain '@', '//', '\\', '?', '#' or control characters.
     */
    private void validatePathSyntax(String path, String what) {
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException(what + " is required");
        }
        if (!path.startsWith("/") || path.startsWith("//")) {
            throw new IllegalArgumentException(what + " must start with a single '/': " + path);
        }
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                throw new IllegalArgumentException(what + " contains control characters");
            }
            if (c == '@' || c == '\\' || c == '?' || c == '#') {
                throw new IllegalArgumentException(what + " contains illegal character '" + c + "': " + path);
            }
            if (c == '/' && i + 1 < path.length() && path.charAt(i + 1) == '/') {
                throw new IllegalArgumentException(what + " must not contain '//': " + path);
            }
        }
    }

    private void validateParamName(String name, String path) {
        if (name.isEmpty()) {
            throw new IllegalArgumentException("Empty path parameter name in path: " + path);
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.';
            if (!ok) {
                throw new IllegalArgumentException(
                        "Invalid path parameter name '" + name + "' in path: " + path);
            }
        }
    }

    // ── Percent-encoding ──────────────────────────────────────────────────────

    /** Encode a path-parameter value as exactly one path segment. */
    private void encodeSegmentValue(String value, StringBuilder out) {
        for (byte b : value.getBytes(StandardCharsets.UTF_8)) {
            int v = b & 0xFF;
            if (isUnreserved(v)) {
                out.append((char) v);
            } else {
                appendPercentEncoded(v, out);
            }
        }
    }

    /**
     * Encode a literal path run: path-legal characters pass through, existing
     * valid {@code %XX} escapes are preserved, everything else (spaces,
     * non-ASCII, stray '%', …) is UTF-8 percent-encoded.
     */
    private void encodeLiteral(String literal, StringBuilder out) {
        int i = 0;
        while (i < literal.length()) {
            char c = literal.charAt(i);
            if (c == '%' && i + 2 < literal.length()
                    && isHexDigit(literal.charAt(i + 1)) && isHexDigit(literal.charAt(i + 2))) {
                out.append('%').append(literal.charAt(i + 1)).append(literal.charAt(i + 2));
                i += 3;
            } else if (isPathLiteralChar(c)) {
                out.append(c);
                i++;
            } else {
                int codePoint = literal.codePointAt(i);
                String text = new String(Character.toChars(codePoint));
                for (byte b : text.getBytes(StandardCharsets.UTF_8)) {
                    appendPercentEncoded(b & 0xFF, out);
                }
                i += Character.charCount(codePoint);
            }
        }
    }

    private String encodedQuery(Map<String, String> queryParams) {
        if (queryParams == null || queryParams.isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, String> entry : queryParams.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (key == null || key.isBlank() || value == null || value.isBlank()) continue;
            if (!out.isEmpty()) out.append('&');
            encodeSegmentValue(key, out);
            out.append('=');
            encodeSegmentValue(value, out);
        }
        return out.toString();
    }

    /** RFC 3986 unreserved: A-Z a-z 0-9 - . _ ~ */
    private boolean isUnreserved(int v) {
        return (v >= 'a' && v <= 'z') || (v >= 'A' && v <= 'Z') || (v >= '0' && v <= '9')
                || v == '-' || v == '.' || v == '_' || v == '~';
    }

    /** Characters allowed literally in a path template run (pchar + '/'). */
    private boolean isPathLiteralChar(char c) {
        if (isUnreserved(c)) return true;
        return switch (c) {
            case '/', '!', '$', '&', '\'', '(', ')', '*', '+', ',', ';', '=', ':' -> true;
            default -> false;
        };
    }

    private boolean isHexDigit(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private void appendPercentEncoded(int byteValue, StringBuilder out) {
        out.append('%').append(HEX[(byteValue >>> 4) & 0xF]).append(HEX[byteValue & 0xF]);
    }

    private String hostForUri(String host) {
        return host.contains(":") ? "[" + host + "]" : host;
    }

    private String stripBrackets(String host) {
        if (host != null && host.length() > 2 && host.startsWith("[") && host.endsWith("]")) {
            return host.substring(1, host.length() - 1);
        }
        return host;
    }
}
