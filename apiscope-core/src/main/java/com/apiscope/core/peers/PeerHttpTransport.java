package com.apiscope.core.peers;

import java.net.URI;
import java.time.Duration;
import java.util.Map;

/**
 * HTTP seam for peer endpoint fetching, so tests can fake peer HTTP
 * without real network access. Implementations must not follow
 * redirects, must honour the timeout, and must stop reading once the
 * response exceeds {@code maxResponseBytes} instead of buffering an
 * unbounded body from a misbehaving peer.
 */
public interface PeerHttpTransport {

    /** One HTTP response: status code plus body bytes (possibly empty). */
    record Response(int status, byte[] body) {
        public Response {
            body = body == null ? new byte[0] : body.clone();
        }

        @Override
        public byte[] body() {
            return body.clone();
        }
    }

    Response get(URI uri, Map<String, String> headers,
                 Duration timeout, int maxResponseBytes) throws PeerFetchException;
}
