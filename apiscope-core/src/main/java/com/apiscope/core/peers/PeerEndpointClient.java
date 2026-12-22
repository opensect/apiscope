package com.apiscope.core.peers;

import com.apiscope.core.scanner.ApiEndpointMetadata;

import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Fetches one peer's endpoint list from
 * {@code GET {peer}/apiscope/api/endpoints} and rebuilds the metadata.
 * The shared peer token travels in the {@code X-ApiScope-Peer-Token}
 * header when configured; it is never logged or included in errors.
 * Only http/https base URLs without userinfo are fetched, redirects are
 * treated as failures (the transport does not follow them), and the
 * response size cap from {@code apiscope.index.peer-max-response-kb} is
 * enforced here as well as in the transport.
 */
public final class PeerEndpointClient {

    public static final String PEER_TOKEN_HEADER = "X-ApiScope-Peer-Token";
    static final String ENDPOINTS_PATH = "/apiscope/api/endpoints";

    private final PeerHttpTransport transport;
    private final PeerEndpointParser parser = new PeerEndpointParser();

    public PeerEndpointClient(PeerHttpTransport transport) {
        this.transport = transport;
    }

    /** Fetched endpoints plus whether parser caps truncated them. */
    public record FetchResult(List<ApiEndpointMetadata> endpoints,
                              boolean truncated) {}

    public List<ApiEndpointMetadata> fetchEndpoints(
            PeerConfig peer, String peerToken, Duration timeout,
            int maxResponseBytes) throws PeerFetchException {
        return fetch(peer, peerToken, timeout, maxResponseBytes)
                .endpoints();
    }

    public FetchResult fetch(
            PeerConfig peer, String peerToken, Duration timeout, int maxResponseBytes)
            throws PeerFetchException {
        if (PeerConfigParser.validBaseUrl(peer.baseUrl()) == null) {
            throw new PeerFetchException(
                    "The peer address is not a valid http(s) base URL.");
        }
        if (maxResponseBytes <= 0) {
            throw new PeerFetchException("The peer response size limit is not valid.");
        }
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        if (peerToken != null && !peerToken.isBlank()) {
            headers.put(PEER_TOKEN_HEADER, peerToken.trim());
        }
        URI uri = URI.create(peer.baseUrl() + ENDPOINTS_PATH);
        PeerHttpTransport.Response response =
                transport.get(uri, headers, timeout, maxResponseBytes);
        if (response.status() != 200) {
            throw new PeerFetchException(response.status() >= 300
                    && response.status() < 400
                    ? "The peer redirected the request; redirects are not "
                            + "followed for peer endpoints."
                    : "The peer returned HTTP " + response.status() + ".");
        }
        byte[] body = response.body();
        if (body.length == 0) {
            throw new PeerFetchException("The peer returned an empty response.");
        }
        if (body.length > maxResponseBytes) {
            throw new PeerFetchException(
                    "The peer response was larger than the configured limit.");
        }
        PeerEndpointParser.Result result =
                parser.parseWithStatus(body, peer);
        return new FetchResult(result.endpoints(), result.truncated());
    }
}
