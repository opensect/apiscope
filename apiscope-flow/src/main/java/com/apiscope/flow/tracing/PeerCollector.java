package com.apiscope.flow.tracing;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Collects spans for one trace from peer APIScope services
 * ({@code GET {peer}/apiscope/api/flow/spans/{traceId}}) and merges them
 * with local spans, deduplicated by service+spanId and sorted by start
 * time. Peers are fetched in parallel under one overall deadline
 * (peer timeout + grace), each response body is streamed with a hard
 * size cap, and at most {@link #MAX_PEERS} peers are ever contacted.
 * A peer that is down, slow, redirects, errors, or answers 200 without
 * a spans list never fails the whole view: the result is marked
 * partial and the peer is named in {@code missingPeers}.
 */
public class PeerCollector {

    private static final Logger log = LoggerFactory.getLogger(PeerCollector.class);
    public static final String PEER_TOKEN_HEADER = "X-ApiScope-Peer-Token";

    /** Max peers contacted per collection (config beyond this is ignored). */
    static final int MAX_PEERS = 20;

    /** Max peer response body; longer bodies mark the peer missing. */
    static final int MAX_PEER_RESPONSE_BYTES = 4 * 1024 * 1024;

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
    private final long deadlineMs;

    public PeerCollector(TracingProperties properties) {
        this(parsePeers(properties.peers()), httpFetcher(properties),
                properties.peerTimeoutSeconds() * 1000L + 1000L);
    }

    PeerCollector(List<Peer> peers, PeerFetcher fetcher) {
        this(peers, fetcher, 5_000L);
    }

    PeerCollector(List<Peer> peers, PeerFetcher fetcher, long deadlineMs) {
        this.peers = peers == null ? List.of()
                : peers.size() <= MAX_PEERS ? peers
                        : List.copyOf(peers.subList(0, MAX_PEERS));
        this.fetcher = fetcher;
        this.deadlineMs = Math.max(100L, deadlineMs);
    }

    public int peerCount() {
        return peers.size();
    }

    /** Configured peer labels (never URLs), for the topology graph. */
    public List<String> peerLabels() {
        return peers.stream().map(Peer::label).toList();
    }

    public MergedTrace collect(String traceId, List<Span> localSpans) {
        Map<String, Span> byServiceAndSpanId = new LinkedHashMap<>();
        if (localSpans != null) {
            localSpans.forEach(span -> {
                if (span != null && span.spanId() != null
                        && !span.spanId().isBlank()) {
                    byServiceAndSpanId.putIfAbsent(
                            dedupKey(span), span);
                }
            });
        }
        List<String> missing = new ArrayList<>();
        if (!peers.isEmpty()) {
            collectFromPeers(traceId, byServiceAndSpanId, missing);
        }
        List<Span> spans = new ArrayList<>(byServiceAndSpanId.values());
        spans.sort(Comparator.comparingLong(Span::startEpochMs));
        List<String> services = spans.stream().map(Span::serviceName)
                .filter(name -> name != null && !name.isBlank())
                .distinct().sorted().toList();
        return new MergedTrace(List.copyOf(spans), services,
                !missing.isEmpty(), List.copyOf(missing));
    }

    private static String dedupKey(Span span) {
        String service = span.serviceName() == null ? "" : span.serviceName();
        return service + "\n" + span.spanId();
    }

    /**
     * Fetch all peers in parallel under one overall deadline; a peer
     * that misses the deadline (or fails) is named missing. Virtual
     * threads keep this cheap and are always shut down.
     */
    private void collectFromPeers(String traceId,
                                  Map<String, Span> byServiceAndSpanId,
                                  List<String> missing) {
        long deadlineNanos = System.nanoTime()
                + TimeUnit.MILLISECONDS.toNanos(deadlineMs);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<List<Span>>> futures = new ArrayList<>();
            for (Peer peer : peers) {
                futures.add(executor.submit(() -> fetcher.fetch(peer, traceId)));
            }
            for (int i = 0; i < peers.size(); i++) {
                Peer peer = peers.get(i);
                try {
                    long remainingMs = TimeUnit.NANOSECONDS.toMillis(
                            deadlineNanos - System.nanoTime());
                    if (remainingMs <= 0) {
                        throw new java.util.concurrent.TimeoutException();
                    }
                    for (Span span : futures.get(i)
                            .get(remainingMs, TimeUnit.MILLISECONDS)) {
                        if (span != null && traceId.equals(span.traceId())
                                && span.spanId() != null
                                && !span.spanId().isBlank()) {
                            byServiceAndSpanId.putIfAbsent(dedupKey(span), span);
                        }
                    }
                } catch (Exception ex) {
                    if (ex instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                    futures.get(i).cancel(true);
                    log.debug("Peer {} span fetch failed: {}", peer.label(),
                            ex.getClass().getSimpleName());
                    missing.add(peer.label());
                }
            }
        }
    }

    /**
     * Parses {@code label=url} or plain URL entries; invalid entries are
     * skipped with a warning that never echoes the entry. Unlabelled
     * peers are named {@code peer-N} — host names are never exposed.
     */
    static List<Peer> parsePeers(List<String> entries) {
        List<Peer> peers = new ArrayList<>();
        Set<String> usedLabels = new HashSet<>();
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
                if (peers.size() >= MAX_PEERS) {
                    log.warn("Ignoring peer entries beyond the maximum of {}",
                            MAX_PEERS);
                    break;
                }
                String base = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
                String effectiveLabel = label == null || label.isBlank()
                        ? "peer-" + (peers.size() + 1) : label;
                // Duplicate labels would make missingPeers ambiguous.
                String unique = effectiveLabel;
                int suffix = 2;
                while (!usedLabels.add(unique)) {
                    unique = effectiveLabel + "-" + suffix++;
                }
                peers.add(new Peer(unique, base));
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
        String peerToken = properties.peerToken() == null
                ? null : properties.peerToken().trim();
        return (peer, traceId) -> {
            RestClient.RequestHeadersSpec<?> spec = client.get()
                    .uri(peer.baseUrl() + "/apiscope/api/flow/spans/" + traceId);
            if (peerToken != null && !peerToken.isBlank()) {
                spec = spec.header(PEER_TOKEN_HEADER, peerToken);
            }
            // Stream with a hard cap; any non-200 (3xx included) marks
            // the peer missing instead of being read as an empty trace.
            String body = spec.exchange((request, response) -> {
                int status = response.getStatusCode().value();
                if (status != 200) {
                    throw new IllegalStateException(
                            "peer answered HTTP " + status);
                }
                try (InputStream in = response.getBody()) {
                    byte[] bytes = in.readNBytes(MAX_PEER_RESPONSE_BYTES + 1);
                    if (bytes.length > MAX_PEER_RESPONSE_BYTES) {
                        throw new IllegalStateException(
                                "peer response exceeded the size cap");
                    }
                    return new String(bytes, StandardCharsets.UTF_8);
                }
            });
            return parseSpans(mapper, body);
        };
    }

    static List<Span> parseSpans(ObjectMapper mapper, String body) throws Exception {
        if (body == null || body.isBlank()) {
            throw new IllegalStateException("peer answered with an empty body");
        }
        JsonNode spansNode = mapper.readTree(body).path("spans");
        List<Span> spans = new ArrayList<>();
        if (!spansNode.isArray()) {
            // 200 without a spans list is not an empty trace — the peer
            // is misbehaving/misconfigured, so the view is partial.
            throw new IllegalStateException("peer answer has no spans list");
        }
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
