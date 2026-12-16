package com.apiscope.flow.serializer;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Responsible solely for converting method arguments and return values to
 * capped JSON strings. Extracted from {@code FlowAspect} (SRP).
 *
 * <p>Isolation contract: no method here ever throws. Serialization problems —
 * including {@link StackOverflowError} from Jackson recursing over a cyclic
 * object graph, or a hostile {@code toString()} — degrade to a placeholder
 * string so tracing can never break or mask the host method being traced.
 *
 * <p>Truncation contract: output is capped at {@link #MAX_JSON_BYTES} UTF-8
 * bytes <em>including</em> the truncation marker. When the serialized form
 * exceeds the cap, the result is a valid JSON string literal containing a
 * labelled preview ({@code "…preview… … [truncated]"}), never a JSON document
 * cut mid-token, and never a split surrogate pair.
 */
@Component
public class TraceSerializer {

    private static final Logger log = LoggerFactory.getLogger(TraceSerializer.class);

    /** Maximum size for input/output fields, in UTF-8 bytes (2 KB). */
    private static final int MAX_JSON_BYTES = 2048;

    /** Maximum size for the error-message field, in UTF-8 bytes. */
    private static final int MAX_ERROR_BYTES = 4096;

    private static final String TRUNCATION_MARKER = "… [truncated]";
    private static final String UNSERIALIZABLE = "\"<unserializable>\"";

    private final ObjectMapper objectMapper;

    public TraceSerializer(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * Serialize a method-args array to a capped JSON string.
     * Falls back to {@link Arrays#toString} when Jackson fails, and to a
     * placeholder when even that fails. Never throws.
     */
    public String serializeArgs(Object[] args) {
        if (args == null) return "null";
        try {
            return capJson(objectMapper.writeValueAsString(args));
        } catch (Throwable t) {
            log.debug("Flow serializer: args serialization failed: {}", t.toString());
        }
        try {
            return capJson(Arrays.toString(args));
        } catch (Throwable t) {
            log.debug("Flow serializer: args toString fallback failed: {}", t.toString());
            return UNSERIALIZABLE;
        }
    }

    /**
     * Serialize a single return value to a capped JSON string.
     * Falls back to {@link Object#toString} when Jackson fails, and to a
     * placeholder when even that fails. Never throws.
     */
    public String serializeValue(Object value) {
        if (value == null) return "null";
        try {
            return capJson(objectMapper.writeValueAsString(value));
        } catch (Throwable t) {
            log.debug("Flow serializer: value serialization failed: {}", t.toString());
        }
        try {
            return capJson(value.toString());
        } catch (Throwable t) {
            log.debug("Flow serializer: value toString fallback failed: {}", t.toString());
            return UNSERIALIZABLE;
        }
    }

    /**
     * Build a concise error message from an exception, including up to 10
     * stack-trace lines, capped at {@link #MAX_ERROR_BYTES} UTF-8 bytes.
     * Never throws, even for exceptions with a hostile {@code getMessage()}.
     */
    public String buildErrorMessage(Throwable ex) {
        try {
            StringBuilder sb = new StringBuilder(ex.getClass().getName());
            String message = ex.getMessage();
            if (message != null) sb.append(": ").append(message);
            StackTraceElement[] trace = ex.getStackTrace();
            int lines = Math.min(trace.length, 10);
            for (int i = 0; i < lines; i++) {
                sb.append("\n  at ").append(trace[i]);
            }
            return capPlainText(sb.toString(), MAX_ERROR_BYTES);
        } catch (Throwable t) {
            log.debug("Flow serializer: error-message build failed: {}", t.toString());
            try {
                return ex.getClass().getName();
            } catch (Throwable ignored) {
                return "Unknown error";
            }
        }
    }

    // ── Private ──────────────────────────────────────────────────────────────

    /**
     * Cap a serialized string at {@link #MAX_JSON_BYTES} UTF-8 bytes. Under
     * the cap the string is returned unchanged; over the cap it is replaced
     * by a JSON string literal holding a labelled preview, so the result is
     * always valid JSON and the marker counts against the cap.
     */
    private String capJson(String s) {
        if (s == null) return "null";
        if (utf8Length(s) <= MAX_JSON_BYTES) return s;

        // Binary-search the longest preview prefix whose JSON-string encoding
        // (preview + marker, quotes and escapes included) fits the byte cap.
        int lo = 0;
        // A preview longer than the byte cap in chars can never fit (every
        // char encodes to at least one byte), so bound the search there.
        int hi = Math.min(s.length(), MAX_JSON_BYTES);
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (encodedPreviewLength(s, mid) <= MAX_JSON_BYTES) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        int cut = avoidSplitSurrogate(s, lo);
        try {
            return objectMapper.writeValueAsString(s.substring(0, cut) + TRUNCATION_MARKER);
        } catch (Throwable t) {
            // Encoding a plain String cannot realistically fail; stay safe anyway.
            log.debug("Flow serializer: preview encoding failed: {}", t.toString());
            return "\"" + TRUNCATION_MARKER + "\"";
        }
    }

    /** UTF-8 byte length of {@code writeValueAsString(s.substring(0, prefix) + marker)}. */
    private int encodedPreviewLength(String s, int prefixLength) {
        try {
            String encoded = objectMapper.writeValueAsString(
                    s.substring(0, avoidSplitSurrogate(s, prefixLength)) + TRUNCATION_MARKER);
            return utf8Length(encoded);
        } catch (Throwable t) {
            return Integer.MAX_VALUE;
        }
    }

    /** Cap plain text at {@code maxBytes} UTF-8 bytes, marker included. */
    private String capPlainText(String s, int maxBytes) {
        if (s == null) return "null";
        if (utf8Length(s) <= maxBytes) return s;
        int budget = maxBytes - utf8Length(TRUNCATION_MARKER);
        int bytes = 0;
        int index = 0;
        while (index < s.length()) {
            int codePoint = s.codePointAt(index);
            int codePointBytes = utf8LengthOfCodePoint(codePoint);
            if (bytes + codePointBytes > budget) break;
            bytes += codePointBytes;
            index += Character.charCount(codePoint);
        }
        return s.substring(0, index) + TRUNCATION_MARKER;
    }

    /** Move a cut index left if it would split a surrogate pair. */
    private static int avoidSplitSurrogate(String s, int cut) {
        if (cut > 0 && cut < s.length() && Character.isHighSurrogate(s.charAt(cut - 1))) {
            return cut - 1;
        }
        return cut;
    }

    private static int utf8Length(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length;
    }

    private static int utf8LengthOfCodePoint(int codePoint) {
        if (codePoint < 0x80) return 1;
        if (codePoint < 0x800) return 2;
        if (codePoint < 0x10000) return 3;
        return 4;
    }
}
