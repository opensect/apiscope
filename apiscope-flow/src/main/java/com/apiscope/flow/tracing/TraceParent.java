package com.apiscope.flow.tracing;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Optional;

/**
 * W3C Trace Context {@code traceparent} handling:
 * {@code version-traceid-spanid-flags}, e.g.
 * {@code 00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01}.
 * Parsing is strict (hex, lengths, non-zero IDs, version {@code ff}
 * rejected); anything invalid yields {@link Optional#empty()} so callers
 * start a new trace instead of crashing the host app.
 */
public final class TraceParent {

    public static final String HEADER = "traceparent";
    public static final String TRACESTATE_HEADER = "tracestate";

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final HexFormat HEX = HexFormat.of();

    private TraceParent() {}

    /** Parsed traceparent: parent span id is the caller's span. */
    public record Parsed(String traceId, String parentSpanId, boolean sampled) {}

    public static Optional<Parsed> parse(String header) {
        if (header == null || header.isBlank()) return Optional.empty();
        String[] parts = header.trim().toLowerCase(java.util.Locale.ROOT).split("-");
        if (parts.length != 4) return Optional.empty();
        String version = parts[0];
        String traceId = parts[1];
        String spanId = parts[2];
        String flags = parts[3];
        if (!version.matches("[0-9a-f]{2}") || version.equals("ff")) return Optional.empty();
        if (!isValidTraceId(traceId) || !isValidSpanId(spanId)) return Optional.empty();
        if (!flags.matches("[0-9a-f]{2}")) return Optional.empty();
        boolean sampled = (Integer.parseInt(flags, 16) & 0x01) == 0x01;
        return Optional.of(new Parsed(traceId, spanId, sampled));
    }

    public static boolean isValidTraceId(String traceId) {
        return traceId != null && traceId.matches("[0-9a-f]{32}")
                && !traceId.equals("0".repeat(32));
    }

    public static boolean isValidSpanId(String spanId) {
        return spanId != null && spanId.matches("[0-9a-f]{16}")
                && !spanId.equals("0".repeat(16));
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
