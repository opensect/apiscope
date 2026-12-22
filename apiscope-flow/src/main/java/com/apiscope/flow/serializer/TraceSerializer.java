package com.apiscope.flow.serializer;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.filter.FilteringGeneratorDelegate;
import com.fasterxml.jackson.core.filter.TokenFilter;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Writer;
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
 * <p>Redaction contract: secret-looking fields (password/token/api-key
 * style names, see {@link SecretRedactor}) are dropped from serialized
 * objects/maps, secret-named arguments/return values are replaced with
 * {@code "***"}, bearer tokens are redacted, and exception messages
 * have secret {@code name=value} pairs redacted. Step payloads are
 * shown in the UI and must not carry credentials.</p>
 *
 * <p>Truncation contract: serialization itself is bounded — Jackson
 * writes through a capped writer that aborts once the cap is exceeded,
 * so a huge object graph is never materialized as a full JSON string
 * before truncation. Output is capped at {@link #MAX_JSON_BYTES} UTF-8
 * bytes <em>including</em> the truncation marker. When the serialized form
 * exceeds the cap, the result is a valid JSON string literal containing a
 * labelled preview ({@code "…preview… … [truncated]"}), never a JSON document
 * cut mid-token, and never a split surrogate pair.
 */
public class TraceSerializer {

    private static final Logger log = LoggerFactory.getLogger(TraceSerializer.class);

    /** Maximum size for input/output fields, in UTF-8 bytes (2 KB). */
    private static final int MAX_JSON_BYTES = 2048;

    /** Maximum size for the error-message field, in UTF-8 bytes. */
    private static final int MAX_ERROR_BYTES = 4096;

    private static final String TRUNCATION_MARKER = "… [truncated]";
    private static final String UNSERIALIZABLE = "\"<unserializable>\"";

    private final ObjectMapper objectMapper;
    /** Copy with one-shot/string guards; the original stays for capping. */
    private final ObjectMapper guardedMapper;

    public TraceSerializer(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.guardedMapper = guardedCopy(objectMapper);
    }

    /**
     * H2: one-shot/streaming/reactive values (Stream, Iterator,
     * InputStream, Reader, Publisher, Future, …) are replaced with a
     * placeholder wherever Jackson meets them — top level, in a
     * collection/map, or as a bean/record field — so tracing never
     * consumes a host object the host still needs. String values are
     * secret-redacted at write time as well.
     */
    private static ObjectMapper guardedCopy(ObjectMapper mapper) {
        try {
            ObjectMapper copy = mapper.copy();
            com.fasterxml.jackson.databind.module.SimpleModule module =
                    new com.fasterxml.jackson.databind.module.SimpleModule(
                            "apiscope-flow-guards");
            com.fasterxml.jackson.databind.JsonSerializer<Object> placeholder =
                    new com.fasterxml.jackson.databind.ser.std.StdSerializer<>(
                            Object.class) {
                        @Override
                        public void serialize(Object value, JsonGenerator gen,
                                com.fasterxml.jackson.databind.SerializerProvider provider)
                                throws IOException {
                            gen.writeString("<not captured: one-shot/streaming value>");
                        }
                    };
            for (Class<?> type : oneShotTypes()) {
                @SuppressWarnings({"unchecked", "rawtypes"})
                Class raw = type;
                module.addSerializer(raw, placeholder);
            }
            module.addSerializer(String.class,
                    new com.fasterxml.jackson.databind.ser.std.StdSerializer<>(
                            String.class) {
                        @Override
                        public void serialize(String value, JsonGenerator gen,
                                com.fasterxml.jackson.databind.SerializerProvider provider)
                                throws IOException {
                            gen.writeString(SecretRedactor.redactText(value));
                        }
                    });
            copy.registerModule(module);
            return copy;
        } catch (Throwable t) {
            log.debug("Flow serializer: guard module unavailable: {}", t.toString());
            return mapper;
        }
    }

    private static volatile java.util.List<Class<?>> oneShotTypesCache;

    private static java.util.List<Class<?>> oneShotTypes() {
        java.util.List<Class<?>> cached = oneShotTypesCache;
        if (cached != null) return cached;
        java.util.List<Class<?>> types = new java.util.ArrayList<>(java.util.List.of(
                java.util.stream.Stream.class,
                java.util.stream.BaseStream.class,
                java.util.Iterator.class,
                java.util.Enumeration.class,
                java.util.Spliterator.class,
                java.io.InputStream.class,
                java.io.Reader.class,
                java.io.OutputStream.class,
                java.io.Writer.class,
                java.nio.channels.Channel.class,
                java.util.concurrent.Future.class,
                java.util.concurrent.Flow.Publisher.class));
        // Optional reactive types, only when present on the classpath.
        for (String name : new String[]{
                "org.reactivestreams.Publisher",
                "reactor.core.publisher.Mono",
                "reactor.core.publisher.Flux",
                "io.reactivex.rxjava3.core.Observable",
                "io.reactivex.rxjava3.core.Single",
                "io.reactivex.rxjava3.core.Maybe",
                "io.reactivex.rxjava3.core.Completable"}) {
            try {
                types.add(Class.forName(name));
            } catch (Throwable ignored) {
                // Library absent: nothing to guard.
            }
        }
        oneShotTypesCache = java.util.List.copyOf(types);
        return oneShotTypesCache;
    }

    /** Top-level one-shot check (also covers types Jackson cannot see). */
    static boolean isOneShot(Object value) {
        if (value == null) return false;
        // A bare Iterable (not a Collection) may be one-shot; Jackson
        // would drain its iterator. Collections are re-iterable.
        if (value instanceof Iterable
                && !(value instanceof java.util.Collection)) return true;
        for (Class<?> type : oneShotTypes()) {
            if (type.isInstance(value)) return true;
        }
        // Name-based backstop for reactive wrappers from other libraries.
        for (Class<?> c = value.getClass(); c != null; c = c.getSuperclass()) {
            if (isReactiveName(c.getName())) return true;
            for (Class<?> iface : c.getInterfaces()) {
                if (isReactiveName(iface.getName())) return true;
            }
        }
        return false;
    }

    private static boolean isReactiveName(String name) {
        return name.endsWith(".Publisher") || name.endsWith(".Mono")
                || name.endsWith(".Flux") || name.endsWith(".Observable");
    }

    /**
     * Serialize a method-args array to a capped JSON string.
     * Falls back to {@link Arrays#toString} when Jackson fails, and to a
     * placeholder when even that fails. Never throws.
     */
    public String serializeArgs(Object[] args) {
        return serializeArgs(args, null);
    }

    /**
     * As {@link #serializeArgs(Object[])}, with parameter names so a
     * secret-named argument (e.g. {@code password}) is redacted even
     * when it is a plain string with no field name to filter on.
     */
    public String serializeArgs(Object[] args, String[] paramNames) {
        if (args == null) return "null";
        try {
            StringBuilder out = new StringBuilder("[");
            for (int i = 0; i < args.length; i++) {
                if (i > 0) out.append(',');
                String name = paramNames != null && i < paramNames.length
                        ? paramNames[i] : null;
                out.append(name != null && SecretRedactor.isSecretName(name)
                        ? "\"" + SecretRedactor.REDACTED + "\""
                        : writeBounded(args[i]));
                if (out.length() > MAX_JSON_BYTES) break;
            }
            out.append(']');
            return capJson(SecretRedactor.redactBearer(out.toString()));
        } catch (Throwable t) {
            log.debug("Flow serializer: args serialization failed: {}", t.toString());
        }
        try {
            return capJson(SecretRedactor.redactText(Arrays.toString(args)));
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
        return serializeValue(value, null);
    }

    /**
     * As {@link #serializeValue(Object)}, with a name hint (usually the
     * method name) so a secret-named result is redacted outright.
     */
    public String serializeValue(Object value, String nameHint) {
        if (value == null) return "null";
        if (nameHint != null && SecretRedactor.isSecretName(nameHint)) {
            return "\"" + SecretRedactor.REDACTED + "\"";
        }
        try {
            return capJson(SecretRedactor.redactBearer(writeBounded(value)));
        } catch (Throwable t) {
            log.debug("Flow serializer: value serialization failed: {}", t.toString());
        }
        try {
            return capJson(SecretRedactor.redactText(value.toString()));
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
            if (message != null) {
                sb.append(": ").append(SecretRedactor.redactText(message));
            }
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
     * Serialize through a writer that aborts past the byte cap, with
     * secret-looking object/map fields filtered out during writing.
     * The (possibly partial) text is returned for {@link #capJson} to
     * turn into a labelled preview; the full JSON is never built.
     */
    private String writeBounded(Object value) throws IOException {
        if (isOneShot(value)) {
            return "\"<not captured: one-shot/streaming value>\"";
        }
        Object toWrite = value instanceof CharSequence text
                ? SecretRedactor.redactText(text.toString()) : value;
        BoundedWriter writer = new BoundedWriter(MAX_JSON_BYTES);
        try (JsonGenerator generator = guardedMapper.getFactory()
                .createGenerator(writer)) {
            // INCLUDE_NON_NULL: everything the filter accepts (all
            // non-secret fields) is written; secret fields return null
            // from includeProperty and are dropped.
            JsonGenerator filtering = new FilteringGeneratorDelegate(
                    generator, new SecretFieldFilter(),
                    TokenFilter.Inclusion.INCLUDE_NON_NULL, true);
            guardedMapper.writeValue(filtering, toWrite);
            filtering.flush();
        } catch (IOException | RuntimeException ex) {
            if (!writer.truncated()) throw ex;
            // Cap reached mid-write: fall through with the preview.
        }
        // When the cap aborted the write, make the preview exceed the
        // cap so capJson replaces it with a labelled truncated preview
        // instead of returning cut-off JSON as if it were complete.
        return writer.truncated()
                ? writer.text() + TRUNCATION_MARKER : writer.text();
    }

    /** Drops secret-looking fields at every nesting level. */
    private static final class SecretFieldFilter extends TokenFilter {
        @Override
        public TokenFilter includeProperty(String name) {
            return SecretRedactor.isSecretName(name) ? null : this;
        }

        @Override
        public TokenFilter filterStartObject() {
            return this;
        }

        @Override
        public TokenFilter filterStartArray() {
            return this;
        }

        @Override
        public TokenFilter includeElement(int index) {
            return this;
        }

        @Override
        public TokenFilter includeRootValue(int index) {
            return this;
        }

        // Scalars under included fields are included; only secret
        // field names are dropped (in includeProperty above).
        @Override public boolean includeString(String value) { return true; }
        @Override public boolean includeNumber(int value) { return true; }
        @Override public boolean includeNumber(long value) { return true; }
        @Override public boolean includeNumber(float value) { return true; }
        @Override public boolean includeNumber(double value) { return true; }
        @Override public boolean includeNumber(java.math.BigDecimal value) {
            return true;
        }
        @Override public boolean includeNumber(java.math.BigInteger value) {
            return true;
        }
        @Override public boolean includeBoolean(boolean value) { return true; }
        @Override public boolean includeNull() { return true; }
        @Override public boolean includeBinary() { return true; }
        @Override public boolean includeRawValue() { return true; }
        @Override public boolean includeEmbeddedValue(Object value) {
            return true;
        }
        @Override public boolean includeEmptyArray(boolean value) { return true; }
        @Override public boolean includeEmptyObject(boolean value) { return true; }
    }

    /** Writer retaining at most {@code limit} chars, then aborting. */
    private static final class BoundedWriter extends Writer {
        private final int limit;
        private final StringBuilder buffer;
        private boolean truncated;

        BoundedWriter(int limit) {
            this.limit = limit;
            this.buffer = new StringBuilder(limit);
        }

        @Override
        public void write(char[] chars, int offset, int length)
                throws IOException {
            int room = limit - buffer.length();
            if (length <= room) {
                buffer.append(chars, offset, length);
                return;
            }
            if (room > 0) buffer.append(chars, offset, room);
            truncated = true;
            throw new IOException("flow serializer cap reached");
        }

        @Override
        public void flush() {
            // Nothing downstream to flush to.
        }

        @Override
        public void close() {
            // Buffer stays readable after generator close.
        }

        boolean truncated() {
            return truncated;
        }

        String text() {
            return buffer.toString();
        }
    }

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
