package com.apiscope.core.aiservice;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

/**
 * HTTP transport seam for {@link AiServiceClient} (same pattern as the
 * peer transport): production uses {@link JdkAiServiceTransport};
 * tests substitute an in-memory stub of the AI service, so no socket
 * or Python process is needed to verify the contract.
 */
interface AiServiceTransport {

    /** One JSON request; {@code body} is null for GET. */
    record Request(String method, URI uri, Map<String, String> headers,
                   String body, Duration timeout) {}

    /** One JSON response. */
    record Response(int status, String body) {}

    /**
     * One streaming (SSE) response. {@code closeAction} closes the
     * underlying connection and is safe to call from another thread
     * while {@code lines} is being consumed — {@code lines.close()}
     * is not (closing a stream during a terminal operation can
     * deadlock). Cancellation must use {@code closeAction}.
     */
    record StreamResponse(int status, Stream<String> lines,
                          Runnable closeAction) {
        public StreamResponse(int status, Stream<String> lines) {
            this(status, lines,
                    lines == null ? () -> {} : lines::close);
        }
    }

    Response send(Request request) throws IOException, InterruptedException;

    CompletableFuture<StreamResponse> sendStream(Request request);
}
