package com.apiscope.flow.url;

import com.apiscope.flow.model.FlowRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.boot.web.context.WebServerInitializedEvent;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.core.env.Environment;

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
public class FlowUrlBuilder implements ApplicationListener<WebServerInitializedEvent> {

    private static final Logger log = LoggerFactory.getLogger(FlowUrlBuilder.class);

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    /** Length caps, consistent with the execute controllers. */
    static final int MAX_PATH_CHARS = 500;
    static final int MAX_PARAM_VALUE_CHARS = 500;
    static final int MAX_QUERY_CHARS = 4_000;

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
        if (!contextPath.isEmpty()
                && (encodedPath.equals(contextPath)
                        || encodedPath.startsWith(contextPath + "/"))) {
            encodedPath = encodedPath.substring(contextPath.length());
        }
        // C1: the inner loopback request must never reach APIScope's own
        // loopback-only/admin endpoints or Actuator, and must not recurse
        // into flow/testing execute. Checked on the decoded, normalised
        // servlet-relative path so encoded, matrix-parameter, dot-segment
        // and duplicate-slash variants cannot slip past.
        assertNotBlockedPath(encodedPath);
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
        if (path.length() > MAX_PATH_CHARS) {
            throw new IllegalArgumentException(
                    "path is too long (max " + MAX_PATH_CHARS + " characters)");
        }

        StringBuilder out = new StringBuilder(path.length());
        int i = 0;
        while (i < path.length()) {
            char c = path.charAt(i);
            if (c == '{') {
                int close = templateClose(path, i);
                if (close < 0) {
                    throw new IllegalArgumentException("Unresolved path parameter in path: " + path);
                }
                String template = path.substring(i + 1, close);
                int colon = template.indexOf(':');
                String name = colon < 0 ? template : template.substring(0, colon);
                String regex = colon < 0 ? null : template.substring(colon + 1);
                validateParamName(name, path);
                String value = pathParams != null ? pathParams.get(name) : null;
                if (value == null || value.isBlank()) {
                    throw new IllegalArgumentException("Missing path parameter: " + name);
                }
                if (value.length() > MAX_PARAM_VALUE_CHARS) {
                    throw new IllegalArgumentException("Path parameter " + name
                            + " is too long (max " + MAX_PARAM_VALUE_CHARS
                            + " characters)");
                }
                if (regex != null && !regex.isBlank()) {
                    validateAgainstRegex(name, value, regex, path);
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
     * Index of the {@code }} closing the template opened at
     * {@code open}, honouring nested braces in regex quantifiers
     * ({@code {id:\\d{2}}}), character classes and escapes.
     * Returns -1 when unterminated.
     */
    private int templateClose(String path, int open) {
        int depth = 0;
        boolean inClass = false;
        for (int i = open; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c == '\\') {
                i++; // escaped char never affects nesting
                continue;
            }
            if (inClass) {
                if (c == ']') inClass = false;
                continue;
            }
            if (c == '[') {
                inClass = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    /**
     * Reject targets under {@code /apiscope/**} or {@code /actuator/**}
     * (including the bare prefixes) after repeated percent-decoding,
     * matrix-parameter stripping, duplicate-slash collapsing and
     * dot-segment resolution. Public so executors can re-check a
     * pre-built URI (defence in depth) with exactly the same rule.
     *
     * @throws IllegalArgumentException with a plain-English message
     */
    public static void assertNotBlockedPath(String encodedPath) {
        assertFirstSegmentNotBlocked(normalisedSegments(encodedPath));
    }

    /**
     * Re-check a fully built target URI, stripping this app's context
     * path first so {@code /ctx/apiscope/...} is judged on the
     * servlet-relative {@code /apiscope/...} it routes to.
     */
    public void assertNotBlockedTarget(URI target) {
        if (target == null) return;
        String rawPath = target.getRawPath() == null ? "" : target.getRawPath();
        // Judge both the full path and the path with the context
        // segment(s) removed, on decoded/normalised segments, so an
        // encoded context segment cannot hide an admin prefix.
        java.util.List<String> segments = normalisedSegments(rawPath);
        int contextSegments = normalisedSegments(encodedContextPath()).size();
        if (contextSegments > 0 && segments.size() > contextSegments) {
            assertFirstSegmentNotBlocked(
                    segments.subList(contextSegments, segments.size()));
        } else if (contextSegments == 0) {
            assertFirstSegmentNotBlocked(segments);
        }
    }

    private static void assertFirstSegmentNotBlocked(
            java.util.List<String> segments) {
        if (!segments.isEmpty()
                && ("apiscope".equals(segments.get(0))
                        || "actuator".equals(segments.get(0)))) {
            throw new IllegalArgumentException(
                    "That path points at APIScope or Actuator itself, so it "
                            + "cannot be run from Flow Tracer or API Testing. "
                            + "Pick one of your app's own endpoints instead.");
        }
    }

    /** Decoded, normalised path segments, lower-cased. */
    private static java.util.List<String> normalisedSegments(String encodedPath) {
        if (encodedPath == null || encodedPath.isBlank()) return java.util.List.of();
        String decoded = encodedPath;
        // Decode repeatedly (bounded) so double-encoded variants such as
        // %2561piscope or %252e%252e/apiscope are judged on what a
        // decoding server/proxy chain would eventually route on. Being
        // conservative here can only block, never allow.
        for (int round = 0; round < 3; round++) {
            String next = percentDecode(decoded);
            if (next.equals(decoded)) break;
            decoded = next;
        }
        java.util.Deque<String> segments = new java.util.ArrayDeque<>();
        for (String raw : decoded.replace('\\', '/').split("/", -1)) {
            int semicolon = raw.indexOf(';');
            String segment = semicolon >= 0 ? raw.substring(0, semicolon) : raw;
            if (segment.isEmpty() || segment.equals(".")) {
                continue; // duplicate slash / current-directory segment
            }
            if (segment.equals("..")) {
                segments.pollLast(); // resolve parent segment, clamped at root
                continue;
            }
            // Trailing dots / embedded control chars are stripped by
            // some containers; judge the segment without them.
            String cleaned = segment.replaceAll("[\\u0000-\\u001F\\u007F]", "")
                    .replaceAll("\\.+$", "");
            if (!cleaned.isEmpty()) {
                segments.addLast(cleaned.toLowerCase(java.util.Locale.ROOT));
            }
        }
        return java.util.List.copyOf(segments);
    }

    /** Percent-decode UTF-8 escapes; malformed escapes are left as-is. */
    private static String percentDecode(String text) {
        StringBuilder out = new StringBuilder(text.length());
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '%' && i + 2 < text.length()
                    && isHexDigitStatic(text.charAt(i + 1))
                    && isHexDigitStatic(text.charAt(i + 2))) {
                bytes.write(Integer.parseInt(text.substring(i + 1, i + 3), 16));
                i += 2;
                continue;
            }
            if (bytes.size() > 0) {
                out.append(bytes.toString(StandardCharsets.UTF_8));
                bytes.reset();
            }
            out.append(c);
        }
        if (bytes.size() > 0) {
            out.append(bytes.toString(StandardCharsets.UTF_8));
        }
        return out.toString();
    }

    private static boolean isHexDigitStatic(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')
                || (c >= 'A' && c <= 'F');
    }

    /** Caller-supplied path-template regexes are length- and work-capped. */
    private static final int MAX_REGEX_CHARS = 128;
    private static final int MAX_REGEX_CHAR_ACCESSES = 50_000;

    /** A {@code {name:regex}} value must match, as Spring routing requires. */
    private void validateAgainstRegex(String name, String value,
                                      String regex, String path) {
        if (regex.length() > MAX_REGEX_CHARS) {
            throw new IllegalArgumentException("Path parameter " + name
                    + " has a pattern that is too long to check safely (max "
                    + MAX_REGEX_CHARS + " characters).");
        }
        java.util.regex.Pattern pattern;
        try {
            pattern = java.util.regex.Pattern.compile(regex);
        } catch (java.util.regex.PatternSyntaxException ex) {
            throw new IllegalArgumentException(
                    "Invalid path parameter pattern in path: " + path);
        }
        boolean matches;
        try {
            // H6 ReDoS guard: the matcher reads the value through a
            // counting CharSequence, so catastrophic backtracking hits a
            // hard work budget instead of pinning a host thread.
            matches = pattern.matcher(new BoundedCharSequence(value)).matches();
        } catch (RegexBudgetExceeded ex) {
            throw new IllegalArgumentException("Path parameter " + name
                    + " has a pattern that is too complex to check safely; "
                    + "simplify the pattern in the path.");
        }
        if (!matches) {
            throw new IllegalArgumentException("Path parameter " + name
                    + " does not match the pattern in the path (" + regex + ")");
        }
    }

    private static final class RegexBudgetExceeded extends RuntimeException {}

    /** CharSequence that aborts regex matching past a character-access budget. */
    private static final class BoundedCharSequence implements CharSequence {
        private final String text;
        private final int[] accesses;

        BoundedCharSequence(String text) {
            this(text, new int[1]);
        }

        private BoundedCharSequence(String text, int[] accesses) {
            this.text = text;
            this.accesses = accesses;
        }

        private void tick() {
            if (++accesses[0] > MAX_REGEX_CHAR_ACCESSES) {
                throw new RegexBudgetExceeded();
            }
        }

        @Override public int length() { tick(); return text.length(); }

        @Override public char charAt(int index) {
            tick();
            return text.charAt(index);
        }

        @Override public CharSequence subSequence(int start, int end) {
            tick();
            return new BoundedCharSequence(text.substring(start, end), accesses);
        }

        @Override public String toString() { return text; }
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
        int templateDepth = 0;
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                throw new IllegalArgumentException(what + " contains control characters");
            }
            if (c == '{') templateDepth++;
            if (c == '}' && templateDepth > 0) templateDepth--;
            // Inside a {name:regex} template, regex characters such as
            // backslash are pattern syntax, not path syntax.
            if (templateDepth == 0
                    && (c == '@' || c == '\\' || c == '?' || c == '#')) {
                throw new IllegalArgumentException(what + " contains illegal character '" + c + "': " + path);
            }
            if (templateDepth == 0 && c == '/'
                    && i + 1 < path.length() && path.charAt(i + 1) == '/') {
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
            if (key == null || key.isBlank()) continue;
            // Blank/null values are meaningful (?q=) and are kept.
            String value = entry.getValue() == null ? "" : entry.getValue();
            if (key.length() > MAX_PARAM_VALUE_CHARS
                    || value.length() > MAX_PARAM_VALUE_CHARS) {
                throw new IllegalArgumentException("Query parameter " + key
                        + " is too long (max " + MAX_PARAM_VALUE_CHARS
                        + " characters)");
            }
            if (!out.isEmpty()) out.append('&');
            encodeSegmentValue(key, out);
            out.append('=');
            encodeSegmentValue(value, out);
            if (out.length() > MAX_QUERY_CHARS) {
                throw new IllegalArgumentException("Query string is too long "
                        + "(max " + MAX_QUERY_CHARS + " characters)");
            }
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
