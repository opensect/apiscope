package com.apiscope.flow.tracing;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Collects spans for one trace from peer APIScope services
 * ({@code GET {peer}/apiscope/api/flow/spans/{traceId}}) and merges them
 * with local spans, deduplicated by spanId and sorted by start time.
 * A peer that is down or slow never fails the whole view: the result is
 * marked partial and the peer is named in {@code missingPeers}.
 */
public class PeerCollector {

    private static final Logger log = LoggerFactory.getLogger(PeerCollector.class);
    public static final String PEER_TOKEN_HEADER = "X-ApiScope-Peer-Token";

    /** One configured peer: display label + base URL. */
    public record Peer(String label, String baseUrl) {}

    /** Merged result: spans, services seen, partial flag, missing peer labels. */
    public record MergedTrace(List<Span> spans, List<String> services,
                              boolean partial, List<String> missingPeers) {}

    /** Fetches one peer's spans; seam for tests (no real network). */
    interface PeerFetcher {
        List<Span> fetch(Peer peer, String traceId) throws Exception;
    }

    private final List<Peer> peers;
    private final PeerFetcher fetcher;

    public PeerCollector(TracingProperties properties) {
        this(parsePeers(properties.peers()), httpFetcher(properties));
    }

    PeerCollector(List<Peer> peers, PeerFetcher fetcher) {
        this.peers = peers;
        this.fetcher = fetcher;
    }

    public int peerCount() {
        return peers.size();
    }

    /** Configured peer labels (never URLs), for the topology graph. */
    public List<String> peerLabels() {
        return peers.stream().map(Peer::label).toList();
    }

    public MergedTrace collect(String traceId, List<Span> localSpans) {
        Map<String, Span> bySpanId = new LinkedHashMap<>();
        localSpans.forEach(span -> bySpanId.putIfAbsent(span.spanId(), span));
        List<String> missing = new ArrayList<>();
        for (Peer peer : peers) {
            try {
                for (Span span : fetcher.fetch(peer, traceId)) {
                    if (traceId.equals(span.traceId())) {
                        bySpanId.putIfAbsent(span.spanId(), span);
                    }
                }
            } catch (Exception ex) {
                log.debug("Peer {} span fetch failed: {}", peer.label(),
                        ex.getClass().getSimpleName());
                missing.add(peer.label());
            }
        }
        List<Span> spans = new ArrayList<>(bySpanId.values());
        spans.sort(Comparator.comparingLong(Span::startEpochMs));
        List<String> services = spans.stream().map(Span::serviceName).distinct().sorted().toList();
        return new MergedTrace(List.copyOf(spans), services,
                !missing.isEmpty(), List.copyOf(missing));
    }

    /**
     * Parses {@code label=url} or plain URL entries; invalid entries are
     * skipped with a warning that never echoes the entry. Unlabelled
     * peers are named {@code peer-N} — host names are never exposed.
     */
    static List<Peer> parsePeers(List<String> entries) {
        List<Peer> peers = new ArrayList<>();
        for (String entry : entries) {
            if (entry == null || entry.isBlank()) continue;
            String label = null;
            String url = entry.trim();
            int equals = url.indexOf('=');
            if (equals > 0 && !url.substring(0, equals).contains("/")) {
                label = url.substring(0, equals).trim();
                url = url.substring(equals + 1).trim();
            }
            try {
                if (label != null && label.chars().anyMatch(Character::isWhitespace)) {
                    throw new IllegalArgumentException("label must not contain spaces");
                }
                URI uri = URI.create(url);
                boolean valid = ("http".equalsIgnoreCase(uri.getScheme())
                        || "https".equalsIgnoreCase(uri.getScheme()))
                        && uri.getHost() != null && uri.getUserInfo() == null
                        && uri.getRawQuery() == null && uri.getRawFragment() == null;
                if (!valid) throw new IllegalArgumentException("not an http(s) base URL");
                String base = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
                peers.add(new Peer(label == null || label.isBlank()
                        ? "peer-" + (peers.size() + 1) : label, base));
            } catch (IllegalArgumentException ex) {
                log.warn("Ignoring an invalid peer entry (must be an http(s) "
                        + "base URL, optionally label=url, with no user name "
                        + "or password)");
            }
        }
        return List.copyOf(peers);
    }

    private static PeerFetcher httpFetcher(TracingProperties properties) {
        // Redirects are never followed: a redirect could bounce the peer
        // token to a host the operator did not configure.
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory() {
            @Override
            protected void prepareConnection(java.net.HttpURLConnection connection,
                                             String httpMethod) throws java.io.IOException {
                super.prepareConnection(connection, httpMethod);
                connection.setInstanceFollowRedirects(false);
            }
        };
        Duration timeout = Duration.ofSeconds(properties.peerTimeoutSeconds());
        factory.setConnectTimeout(timeout);
        factory.setReadTimeout(timeout);
        RestClient client = RestClient.builder().requestFactory(factory).build();
        ObjectMapper mapper = new ObjectMapper();
        return (peer, traceId) -> {
            RestClient.RequestHeadersSpec<?> spec = client.get()
                    .uri(peer.baseUrl() + "/apiscope/api/flow/spans/" + traceId);
            if (properties.peerToken() != null && !properties.peerToken().isBlank()) {
                spec = spec.header(PEER_TOKEN_HEADER, properties.peerToken());
            }
            String body = spec.retrieve().body(String.class);
            return parseSpans(mapper, body);
        };
    }

    static List<Span> parseSpans(ObjectMapper mapper, String body) throws Exception {
        if (body == null || body.isBlank()) return List.of();
        JsonNode spansNode = mapper.readTree(body).path("spans");
        List<Span> spans = new ArrayList<>();
        if (!spansNode.isArray()) return spans;
        for (JsonNode node : spansNode) {
            Map<String, Object> attributes = new LinkedHashMap<>();
            node.path("attributes").fields().forEachRemaining(entry ->
                    attributes.put(entry.getKey(), jsonValue(entry.getValue())));
            spans.add(new Span(
                    node.path("traceId").asText(),
                    node.path("spanId").asText(),
                    node.path("parentSpanId").isNull() ? null
                            : node.path("parentSpanId").asText(null),
                    node.path("serviceName").asText(),
                    node.path("operationName").asText(),
                    node.path("kind").asText(),
                    node.path("startEpochMs").asLong(),
                    node.path("endEpochMs").asLong(),
                    node.path("durationMs").asLong(),
                    node.path("status").asText(),
                    attributes));
        }
        return spans;
    }

    private static Object jsonValue(JsonNode node) {
        if (node.isNumber()) return node.numberValue();
        if (node.isBoolean()) return node.booleanValue();
        if (node.isNull()) return null;
        return node.asText();
    }
}
