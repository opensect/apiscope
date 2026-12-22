package com.apiscope.flow.tracing;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * W3C Trace Context {@code traceparent} handling:
 * {@code version-traceid-spanid-flags}, e.g.
 * {@code 00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01}.
 * Parsing is strict (hex, lengths, non-zero IDs, version {@code ff}
 * rejected); anything invalid yields {@link Optional#empty()} so callers
 * start a new trace instead of crashing the host app.
 *
 * <p>{@code tracestate} is validated against the W3C grammar and length
 * cap before it is stored or propagated (M9): an invalid or oversized
 * value is dropped, never echoed downstream.</p>
 */
public final class TraceParent {

    public static final String HEADER = "traceparent";
    public static final String TRACESTATE_HEADER = "tracestate";

    /** W3C tracestate limits: 512 chars total, at most 32 list members. */
    static final int MAX_TRACESTATE_CHARS = 512;
    private static final int MAX_TRACESTATE_MEMBERS = 32;
    /** A traceparent header longer than this is not a traceparent. */
    private static final int MAX_TRACEPARENT_CHARS = 128;

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final HexFormat HEX = HexFormat.of();
    private static final Pattern TWO_HEX = Pattern.compile("[0-9a-f]{2}");
    private static final Pattern TRACE_ID = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern SPAN_ID = Pattern.compile("[0-9a-f]{16}");
    // W3C tracestate key: simple or multi-tenant form.
    private static final Pattern TRACESTATE_KEY = Pattern.compile(
            "[a-z][a-z0-9_\\-*/]{0,255}|[a-z0-9][a-z0-9_\\-*/]{0,240}@[a-z][a-z0-9_\\-*/]{0,13}");

    private TraceParent() {}

    /** Parsed traceparent: parent span id is the caller's span. */
    public record Parsed(String traceId, String parentSpanId, boolean sampled) {}

    public static Optional<Parsed> parse(String header) {
        if (header == null || header.isBlank()
                || header.length() > MAX_TRACEPARENT_CHARS) {
            return Optional.empty();
        }
        String[] parts = header.trim().toLowerCase(java.util.Locale.ROOT).split("-");
        if (parts.length != 4) return Optional.empty();
        String version = parts[0];
        String traceId = parts[1];
        String spanId = parts[2];
        String flags = parts[3];
        if (!TWO_HEX.matcher(version).matches() || version.equals("ff")) {
            return Optional.empty();
        }
        if (!isValidTraceId(traceId) || !isValidSpanId(spanId)) {
            return Optional.empty();
        }
        if (!TWO_HEX.matcher(flags).matches()) return Optional.empty();
        boolean sampled = (Integer.parseInt(flags, 16) & 0x01) == 0x01;
        return Optional.of(new Parsed(traceId, spanId, sampled));
    }

    public static boolean isValidTraceId(String traceId) {
        return traceId != null && traceId.length() == 32
                && TRACE_ID.matcher(traceId).matches()
                && !traceId.equals("0".repeat(32));
    }

    public static boolean isValidSpanId(String spanId) {
        return spanId != null && spanId.length() == 16
                && SPAN_ID.matcher(spanId).matches()
                && !spanId.equals("0".repeat(16));
    }

    /**
     * Validate a {@code tracestate} header value. Returns the trimmed
     * value when it conforms to the W3C grammar (key=value list members,
     * printable value range, no duplicate keys, length/member caps),
     * otherwise {@code null} so the value is dropped.
     */
    public static String validateTracestate(String tracestate) {
        if (tracestate == null) return null;
        String value = tracestate.trim();
        if (value.isEmpty() || value.length() > MAX_TRACESTATE_CHARS) {
            return null;
        }
        String[] members = value.split(",", -1);
        if (members.length > MAX_TRACESTATE_MEMBERS) return null;
        java.util.Set<String> keys = new java.util.HashSet<>();
        for (String rawMember : members) {
            String member = rawMember.trim();
            int equals = member.indexOf('=');
            if (equals <= 0) return null;
            String key = member.substring(0, equals);
            String memberValue = member.substring(equals + 1);
            if (!TRACESTATE_KEY.matcher(key).matches()) return null;
            if (!keys.add(key)) return null; // duplicate key
            if (memberValue.isEmpty() || memberValue.length() > 256) {
                return null;
            }
            // W3C value: 0x20-0x2B, 0x2D-0x3C, 0x3E-0x7E; no trailing space.
            if (memberValue.endsWith(" ")) return null;
            for (int i = 0; i < memberValue.length(); i++) {
                char c = memberValue.charAt(i);
                boolean ok = (c >= 0x20 && c <= 0x2B)
                        || (c >= 0x2D && c <= 0x3C)
                        || (c >= 0x3E && c <= 0x7E);
                if (!ok) return null;
            }
        }
        return value;
    }

    public static String newTraceId() {
        return randomHex(16);
    }

    public static String newSpanId() {
        return randomHex(8);
    }

    /**
     * Whether an existing {@code traceparent} header belongs to this
     * trace (set by APIScope earlier in the call chain) rather than to
     * the host app's own tracing, which must never be overwritten.
     */
    public static boolean isOurs(String header, String traceId) {
        return parse(header)
                .map(parsed -> parsed.traceId().equals(traceId))
                .orElse(false);
    }

    /** Formats a traceparent header for propagation to the next service. */
    public static String format(String traceId, String spanId, boolean sampled) {
        return "00-" + traceId + "-" + spanId + "-" + (sampled ? "01" : "00");
    }

    private static String randomHex(int bytes) {
        byte[] buffer = new byte[bytes];
        String hex;
        do {
            RANDOM.nextBytes(buffer);
            hex = HEX.formatHex(buffer);
        } while (hex.chars().allMatch(c -> c == '0'));
        return hex;
    }
}
