package com.apiscope.core.peers;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.scanner.ApiEndpointMetadata;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** Shared fixtures for peer aggregation tests (fake HTTP, no network). */
final class PeerTestSupport {

    private PeerTestSupport() {}

    static ApiScopeProperties props(List<String> peers, String peerToken) {
        return props(peers, peerToken, List.of(), null,
                ApiScopeProperties.Index.defaults());
    }

    static ApiScopeProperties props(List<String> peers, String peerToken,
                                    List<String> tracingPeers, String tracingToken,
                                    ApiScopeProperties.Index index) {
        return new ApiScopeProperties(
                true,
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of()), null,
                ApiScopeProperties.AiService.defaults(),
                new ApiScopeProperties.Tracing(true, null, tracingPeers,
                        tracingToken, 1.0, 10000, 2),
                peers, peerToken, index, ApiScopeProperties.Security.defaults(),
                ApiScopeProperties.Graph.defaults());
    }

    static ApiEndpointMetadata endpoint(String service, String method, String path) {
        return new ApiEndpointMetadata(path, method, "UserController",
                "com.example", "handleUsers", "List users",
                List.of(), List.of(), List.of(), null, List.of(), "UserResponse",
                false, false, service, List.of(), List.of(), List.of(), List.of());
    }

    /** Fake peer HTTP seam capturing exactly what the client sent. */
    static final class FakeTransport implements PeerHttpTransport {

        interface Handler {
            Response handle(URI uri) throws PeerFetchException;
        }

        // Peer fetches run in parallel (virtual threads), so the
        // capture fields must be thread-safe: a plain int counter
        // loses increments and made the cap test flaky in CI.
        volatile Handler handler = uri -> respond(200, "[]");
        volatile URI lastUri;
        volatile Map<String, String> lastHeaders = Map.of();
        volatile Duration lastTimeout;
        volatile int lastMaxResponseBytes;
        final AtomicInteger calls = new AtomicInteger();

        static Response respond(int status, String body) {
            return new Response(status, body.getBytes(StandardCharsets.UTF_8));
        }

        void respondWith(String body) {
            handler = uri -> respond(200, body);
        }

        void failWith(String message) {
            handler = uri -> {
                throw new PeerFetchException(message);
            };
        }

        @Override
        public Response get(URI uri, Map<String, String> headers,
                            Duration timeout, int maxResponseBytes)
                throws PeerFetchException {
            lastUri = uri;
            lastHeaders = headers;
            lastTimeout = timeout;
            lastMaxResponseBytes = maxResponseBytes;
            calls.incrementAndGet();
            return handler.handle(uri);
        }
    }
}
