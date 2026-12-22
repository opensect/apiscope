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
    /** Malformed NO_PROXY entries warn once, never per peer call. */
    private static final java.util.concurrent.atomic.AtomicBoolean
            WARNED_MALFORMED_NO_PROXY =
            new java.util.concurrent.atomic.AtomicBoolean();
    public static final String PEER_TOKEN_HEADER = "X-ApiScope-Peer-Token";

    /** Max peers contacted per collection (config beyond this is ignored). */
    static final int MAX_PEERS = 20;

    /** Max peer response body; longer bodies mark the peer missing. */
    static final int MAX_PEER_RESPONSE_BYTES = 4 * 1024 * 1024;

    /** Caps on merged/parsed peer data (H5): a peer cannot flood the view. */
    static final int MAX_SPANS_PER_PEER = 2_000;
    static final int MAX_MERGED_SPANS = 10_000;
    static final int MAX_ATTRIBUTES_PER_SPAN = 32;
    static final int MAX_ATTRIBUTE_KEY_CHARS = 128;
    static final int MAX_ATTRIBUTE_VALUE_CHARS = 512;
    static final int MAX_SPAN_FIELD_CHARS = 512;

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
            for (Span span : localSpans) {
                if (byServiceAndSpanId.size() >= MAX_MERGED_SPANS) break;
                if (span != null && span.spanId() != null
                        && !span.spanId().isBlank()) {
                    byServiceAndSpanId.putIfAbsent(
                            dedupKey(span), sanitiseSpan(span));
                }
            }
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
        // Not try-with-resources: ExecutorService.close() waits for
        // tasks that ignore interruption, which would break the total
        // deadline (H5). Shutdown-now and walk away instead; virtual
        // threads are cheap and the HTTP fetcher has its own timeouts.
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        try {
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
                    List<Span> fetched = futures.get(i)
                            .get(remainingMs, TimeUnit.MILLISECONDS);
                    int accepted = 0;
                    if (fetched != null) {
                        for (Span span : fetched) {
                            if (accepted >= MAX_SPANS_PER_PEER
                                    || byServiceAndSpanId.size()
                                            >= MAX_MERGED_SPANS) {
                                break;
                            }
                            if (span != null && traceId.equals(span.traceId())
                                    && span.spanId() != null
                                    && !span.spanId().isBlank()) {
                                byServiceAndSpanId.putIfAbsent(
                                        dedupKey(span), sanitiseSpan(span));
                                accepted++;
                            }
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
        } finally {
            executor.shutdownNow();
        }
    }

    /**
     * Cap a span's string fields and attributes and drop null
     * attributes, whether it came from a peer or the local store.
     */
    private static Span sanitiseSpan(Span span) {
        Map<String, Object> attributes = new LinkedHashMap<>();
        if (span.attributes() != null) {
            for (Map.Entry<String, Object> entry : span.attributes().entrySet()) {
                if (attributes.size() >= MAX_ATTRIBUTES_PER_SPAN) break;
                if (entry.getKey() == null || entry.getValue() == null) continue;
                Object value = entry.getValue() instanceof String text
                        ? cap(text, MAX_ATTRIBUTE_VALUE_CHARS) : entry.getValue();
                attributes.put(cap(entry.getKey(), MAX_ATTRIBUTE_KEY_CHARS), value);
            }
        }
        return new Span(span.traceId(), cap(span.spanId(), MAX_SPAN_FIELD_CHARS),
                cap(span.parentSpanId(), MAX_SPAN_FIELD_CHARS),
                cap(span.serviceName(), MAX_SPAN_FIELD_CHARS),
                cap(span.operationName(), MAX_SPAN_FIELD_CHARS),
                cap(span.kind(), 32),
                span.startEpochMs(), span.endEpochMs(), span.durationMs(),
                cap(span.status(), 32), attributes);
    }

    private static String cap(String text, int maxChars) {
        if (text == null) return null;
        return text.length() <= maxChars ? text : text.substring(0, maxChars);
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

            @Override
            protected java.net.HttpURLConnection openConnection(
                    java.net.URL url, java.net.Proxy proxy)
                    throws java.io.IOException {
                // Per-peer proxy resolution (configured property,
                // then HTTP(S)_PROXY environment, NO_PROXY bypass);
                // never the JVM-wide proxy selector.
                return (java.net.HttpURLConnection) url.openConnection(
                        resolvePeerProxy(url.toString(),
                                properties.peerProxy(),
                                properties.peerNoProxy(),
                                System.getenv()));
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

    /**
     * Proxy for one peer URL. Mirrors the core module's PeerProxy
     * (flow has no core dependency): explicit property first, then
     * {@code HTTP(S)_PROXY} environment by scheme, with
     * {@code peer-no-proxy}/{@code NO_PROXY} bypass ({@code *},
     * leading-dot subdomains, optional {@code :port}). Proxy URLs
     * with credentials are ignored. Direct otherwise.
     */
    static java.net.Proxy resolvePeerProxy(String peerUrl,
                                           String configuredProxy,
                                           List<String> configuredNoProxy,
                                           Map<String, String> environment) {
        URI uri;
        try {
            uri = URI.create(peerUrl);
        } catch (IllegalArgumentException ex) {
            return java.net.Proxy.NO_PROXY;
        }
        String host = uri.getHost();
        if (host == null) return java.net.Proxy.NO_PROXY;
        int port = uri.getPort() > 0 ? uri.getPort()
                : "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
        if (noProxyMatches(configuredNoProxy, host, port)) {
            return java.net.Proxy.NO_PROXY;
        }
        String envNoProxy = firstSet(environment.get("NO_PROXY"),
                environment.get("no_proxy"));
        if (envNoProxy != null && noProxyMatches(
                List.of(envNoProxy.split(",")), host, port)) {
            return java.net.Proxy.NO_PROXY;
        }
        String proxyUrl = validProxyUrl(configuredProxy);
        if (proxyUrl == null) {
            String name = "https".equalsIgnoreCase(uri.getScheme())
                    ? "HTTPS_PROXY" : "HTTP_PROXY";
            proxyUrl = validProxyUrl(firstSet(environment.get(name),
                    environment.get(name.toLowerCase(
                            java.util.Locale.ROOT))));
        }
        if (proxyUrl == null) return java.net.Proxy.NO_PROXY;
        URI proxy = URI.create(proxyUrl);
        int proxyPort = proxy.getPort() > 0 ? proxy.getPort()
                : "https".equalsIgnoreCase(proxy.getScheme()) ? 443 : 80;
        return new java.net.Proxy(java.net.Proxy.Type.HTTP,
                new java.net.InetSocketAddress(proxy.getHost(), proxyPort));
    }

    private static String validProxyUrl(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            URI uri = URI.create(value.trim());
            int port = uri.getPort();
            boolean ok = ("http".equalsIgnoreCase(uri.getScheme())
                    || "https".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null && uri.getUserInfo() == null
                    // -1 = no port written; else a real TCP port.
                    && (port == -1 || (port >= 1 && port <= 65535));
            return ok ? value.trim() : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static boolean noProxyMatches(List<String> entries,
                                          String host, int port) {
        if (entries == null) return false;
        String normalized = host.toLowerCase(java.util.Locale.ROOT);
        for (String raw : entries) {
            if (raw == null) continue;
            String entry = raw.trim().toLowerCase(java.util.Locale.ROOT);
            if (entry.isEmpty()) continue;
            if (entry.equals("*")) return true;
            int colon = entry.lastIndexOf(':');
            if (colon > 0 && entry.indexOf(':') == colon) {
                String entryPort = entry.substring(colon + 1);
                if (!entryPort.isEmpty() && entryPort.chars()
                        .allMatch(Character::isDigit)) {
                    // Guarded parse (mirrors core PeerProxy): a huge
                    // digit string or a port above 65535 is a
                    // malformed entry — ignore it with one plain
                    // warning, never throw into a peer call.
                    long parsed;
                    try {
                        parsed = Long.parseLong(entryPort);
                    } catch (NumberFormatException ex) {
                        parsed = -1;
                    }
                    if (parsed < 1 || parsed > 65535) {
                        if (WARNED_MALFORMED_NO_PROXY
                                .compareAndSet(false, true)) {
                            log.warn("Ignoring a malformed no-proxy "
                                    + "entry with an invalid port; peer "
                                    + "proxy bypass entries must look "
                                    + "like host or host:port with a "
                                    + "port between 1 and 65535.");
                        }
                        continue;
                    }
                    if (parsed != port) continue;
                    entry = entry.substring(0, colon);
                }
            }
            if (entry.startsWith(".")) {
                if (normalized.endsWith(entry)
                        || normalized.equals(entry.substring(1))) {
                    return true;
                }
            } else if (normalized.equals(entry)
                    || normalized.endsWith("." + entry)) {
                return true;
            }
        }
        return false;
    }

    private static String firstSet(String first, String second) {
        if (first != null && !first.isBlank()) return first.trim();
        if (second != null && !second.isBlank()) return second.trim();
        return null;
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
            if (spans.size() >= MAX_SPANS_PER_PEER) break;
            Map<String, Object> attributes = new LinkedHashMap<>();
            node.path("attributes").fields().forEachRemaining(entry -> {
                if (attributes.size() >= MAX_ATTRIBUTES_PER_SPAN) return;
                Object value = jsonValue(entry.getValue());
                if (value == null) return; // null attributes are dropped
                if (value instanceof String text) {
                    value = cap(text, MAX_ATTRIBUTE_VALUE_CHARS);
                }
                attributes.put(cap(entry.getKey(), MAX_ATTRIBUTE_KEY_CHARS),
                        value);
            });
            spans.add(new Span(
                    cap(node.path("traceId").asText(), MAX_SPAN_FIELD_CHARS),
                    cap(node.path("spanId").asText(), MAX_SPAN_FIELD_CHARS),
                    node.path("parentSpanId").isNull() ? null
                            : cap(node.path("parentSpanId").asText(null),
                                    MAX_SPAN_FIELD_CHARS),
                    cap(node.path("serviceName").asText(), MAX_SPAN_FIELD_CHARS),
                    cap(node.path("operationName").asText(), MAX_SPAN_FIELD_CHARS),
                    cap(node.path("kind").asText(), 32),
                    node.path("startEpochMs").asLong(),
                    node.path("endEpochMs").asLong(),
                    node.path("durationMs").asLong(),
                    cap(node.path("status").asText(), 32),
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
