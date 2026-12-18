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

    /** One streaming (SSE) response; caller closes {@code lines}. */
    record StreamResponse(int status, Stream<String> lines) {}

    Response send(Request request) throws IOException, InterruptedException;

    CompletableFuture<StreamResponse> sendStream(Request request);
}
