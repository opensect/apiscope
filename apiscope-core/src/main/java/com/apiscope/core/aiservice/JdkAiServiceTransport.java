package com.apiscope.core.aiservice;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Spliterators;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * Production {@link AiServiceTransport} on the JDK HTTP client. The AI
 * service is a local companion process, so connections never go
 * through a JVM-wide HTTP proxy configured for other traffic — that
 * also keeps the service token and forwarded provider keys off any
 * proxy.
 *
 * <p>Responses are read with hard byte caps
 * ({@code apiscope.ai-service.max-response-kb} /
 * {@code max-stream-response-kb}): a misbehaving or impostor service
 * cannot exhaust host memory with an unbounded body, and a single
 * streaming line is bounded too. Closing a stream's lines closes the
 * underlying connection, which is what makes client-disconnect
 * cancellation actually stop the service-side stream.</p>
 */
final class JdkAiServiceTransport implements AiServiceTransport {

    /** The service answered with more data than the configured cap. */
    static final class ResponseTooLargeException extends IOException {
        ResponseTooLargeException(String message) {
            super(message);
        }
    }

    private final HttpClient http;
    private final int maxResponseBytes;
    private final int maxStreamBytes;

    JdkAiServiceTransport(Duration connectTimeout, int maxResponseBytes,
                          int maxStreamBytes) {
        this.http = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .proxy(HttpClient.Builder.NO_PROXY)
                .build();
        this.maxResponseBytes = Math.max(1024, maxResponseBytes);
        this.maxStreamBytes = Math.max(1024, maxStreamBytes);
    }

    @Override
    public Response send(Request request)
            throws IOException, InterruptedException {
        HttpResponse<InputStream> response = http.send(
                toHttpRequest(request),
                HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream body = response.body()) {
            byte[] bytes = body.readNBytes(maxResponseBytes + 1);
            if (bytes.length > maxResponseBytes) {
                throw new ResponseTooLargeException(
                        "AI service response exceeded the configured cap");
            }
            return new Response(response.statusCode(),
                    new String(bytes, StandardCharsets.UTF_8));
        }
    }

    @Override
    public CompletableFuture<StreamResponse> sendStream(Request request) {
        return http.sendAsync(toHttpRequest(request),
                        HttpResponse.BodyHandlers.ofInputStream())
                .thenApply(response -> {
                    var closed = new java.util.concurrent.atomic
                            .AtomicBoolean();
                    Runnable closeAction = () -> {
                        if (closed.compareAndSet(false, true)) {
                            try {
                                response.body().close();
                            } catch (IOException ignored) {
                                // Already gone; cancel is best-effort.
                            }
                        }
                    };
                    return new StreamResponse(response.statusCode(),
                            boundedLines(response.body(), closeAction,
                                    maxResponseBytes, maxStreamBytes),
                            closeAction);
                });
    }

    /**
     * Lazily-read lines over the response body: total bytes and each
     * line are capped, and closing the stream closes the connection.
     */
    static Stream<String> boundedLines(InputStream body,
                                       Runnable closeAction,
                                       int maxResponseBytes,
                                       int maxStreamBytes) {
        InputStream counted = new CountingInputStream(body, maxStreamBytes);
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(counted, StandardCharsets.UTF_8));
        int maxLineChars = Math.max(1024, maxResponseBytes);
        Iterator<String> iterator = new Iterator<>() {
            private String next;
            private boolean loaded;

            @Override
            public boolean hasNext() {
                if (!loaded) {
                    next = readLine();
                    loaded = true;
                }
                return next != null;
            }

            @Override
            public String next() {
                if (!hasNext()) throw new NoSuchElementException();
                String value = next;
                next = null;
                loaded = false;
                return value;
            }

            private String readLine() {
                try {
                    return readBoundedLine(reader, maxLineChars);
                } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                }
            }
        };
        return StreamSupport.stream(
                        Spliterators.spliteratorUnknownSize(iterator, 0),
                        false)
                .onClose(closeAction);
    }

    /** One line, excess discarded; null at end of stream. */
    static String readBoundedLine(BufferedReader reader, int maxChars)
            throws IOException {
        StringBuilder line = new StringBuilder();
        boolean truncated = false;
        int ch;
        while ((ch = reader.read()) != -1) {
            if (ch == '\n') return finish(line, truncated);
            if (ch == '\r') continue;
            if (line.length() < maxChars) {
                line.append((char) ch);
            } else {
                truncated = true;
            }
        }
        return line.isEmpty() && !truncated ? null
                : finish(line, truncated);
    }

    private static String finish(StringBuilder line, boolean truncated) {
        return truncated ? line + "…[truncated]" : line.toString();
    }

    /** Fails the read once more than {@code cap} bytes have flowed. */
    private static final class CountingInputStream extends InputStream {
        private final InputStream delegate;
        private final long cap;
        private long count;

        CountingInputStream(InputStream delegate, long cap) {
            this.delegate = delegate;
            this.cap = cap;
        }

        @Override
        public int read() throws IOException {
            int value = delegate.read();
            if (value != -1 && ++count > cap) throw tooLarge();
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length)
                throws IOException {
            int read = delegate.read(buffer, offset, length);
            if (read > 0) {
                count += read;
                if (count > cap) throw tooLarge();
            }
            return read;
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }

        private ResponseTooLargeException tooLarge() {
            return new ResponseTooLargeException(
                    "AI service stream exceeded the configured cap");
        }
    }

    private HttpRequest toHttpRequest(Request request) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(request.uri())
                .timeout(request.timeout());
        request.headers().forEach(builder::header);
        if ("GET".equals(request.method())) {
            builder.GET();
        } else {
            builder.method(request.method(),
                    HttpRequest.BodyPublishers.ofString(
                            request.body() == null ? "" : request.body(),
                            StandardCharsets.UTF_8));
        }
        return builder.build();
    }
}
