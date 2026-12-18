package com.apiscope.core.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.util.List;

/**
 * Configuration properties for APIScope (prefix: {@code apiscope}).
 * Validated at startup — invalid values cause a clear failure instead of a silent runtime bug.
 *
 * <p>All AI work (chat, embeddings, indexing, mock-data generation, model
 * listing, provider settings and usage) lives in the separate Python
 * APIScope AI service. This Java side only scans endpoints and talks to
 * that service over HTTP; see {@code apiscope.ai-service.*} below. There
 * are no LLM provider, API-key, embedding or vector-store properties in
 * Java any more.</p>
 *
 * <pre>
 * apiscope.enabled=true
 * apiscope.ai-service.enabled=true          # false = AI features off, everything else works
 * apiscope.ai-service.base-url=http://127.0.0.1:8765
 * apiscope.ai-service.token=...             # optional; sent as X-APIScope-AI-Token
 * apiscope.ai-service.connect-timeout-seconds=2
 * apiscope.ai-service.read-timeout-seconds=120
 * apiscope.ai-service.stream-timeout-seconds=300
 * apiscope.ai-service.status-timeout-seconds=2
 * apiscope.ai-service.status-cache-seconds=5
 * apiscope.ai-service.sync-retry-initial-delay-seconds=5
 * apiscope.ai-service.sync-retry-max-delay-seconds=60
 * apiscope.ai-service.sync-retry-max-attempts=0   # 0 = keep retrying until the service is back
 * apiscope.rate-limit.enabled=true
 * apiscope.rate-limit.requests-per-minute=20
 * apiscope.rate-limit.trusted-proxies=10.0.0.1,10.0.0.2  # optional; empty = never trust X-Forwarded-For
 * apiscope.cors.allowed-origins=            # empty = same-origin only (default);
 *                                           # list origins explicitly for a dev UI,
 *                                           # e.g. http://localhost:5173
 * apiscope.admin-token=...                  # optional; when set, POST /admin/reindex requires
 *                                           # a matching X-ApiScope-Admin-Token header
 * apiscope.tracing.enabled=false            # distributed tracing (flow module)
 * apiscope.tracing.service-name=            # default: spring.application.name
 * apiscope.tracing.peers=                   # peer base URLs, optionally label=url
 * apiscope.tracing.peer-token=              # optional shared token for peer span fetch
 * apiscope.tracing.sampling-ratio=1.0       # fraction of new traces sampled
 * apiscope.tracing.max-spans=10000          # in-memory span retention cap
 * apiscope.tracing.peer-timeout-seconds=2   # per-peer span fetch timeout
 * apiscope.peers=                           # shared peers for aggregation + tracing;
 *                                           # overrides apiscope.tracing.peers when set
 * apiscope.peer-token=                      # shared peer token; overrides tracing token
 * apiscope.index.peer-refresh-seconds=300   # peer endpoint refresh; 0 disables periodic
 * apiscope.index.peer-timeout-seconds=5     # peer endpoint fetch timeout
 * apiscope.index.peer-max-response-kb=1024  # peer endpoint payload cap
 * apiscope.security.allow-remote-admin=false # explicit remote reindex/mock opt-out
 * apiscope.graph.enabled=true               # interactive Graph view + /graph/* APIs
 * apiscope.graph.topology-window-minutes=60 # default topology/traffic window
 * apiscope.graph.topology-window-options-minutes=5,15,60,360 # UI window choices
 * apiscope.graph.refresh-seconds=5          # Graph view live-refresh interval
 * apiscope.graph.max-nodes=200              # topology/database node cap
 * apiscope.graph.traffic-bucket-seconds=10  # traffic time-series bucket size
 * apiscope.graph.traffic-retention-buckets=180 # traffic buckets kept per endpoint
 * apiscope.graph.traffic-max-endpoints=500  # endpoints tracked for traffic
 * apiscope.graph.max-beans=300              # bean-graph node cap
 * apiscope.graph.recent-traces-limit=20     # traces returned per node/edge click
 * apiscope.graph.record-all-requests=true   # record server spans for ordinary
 *                                           # traffic too (feeds topology)
 * </pre>
 */
@ConfigurationProperties(prefix = "apiscope")
@Validated
public record ApiScopeProperties(
        @DefaultValue("true")                              boolean   enabled,
        @DefaultValue @Valid                               RateLimit rateLimit,
        @DefaultValue @Valid                               Cors      cors,
        String                                             adminToken,
        @DefaultValue @Valid                               AiService aiService,
        @DefaultValue @Valid                               Tracing   tracing,
        List<String>                                       peers,
        String                                             peerToken,
        @DefaultValue @Valid                               Index     index,
        @DefaultValue @Valid                               Security  security,
        @DefaultValue @Valid                               Graph     graph
) {

    // @ConstructorBinding: with the convenience constructors below, Boot
    // cannot infer which constructor binds apiscope.* and would fall back
    // to a (nonexistent) default constructor, failing context startup.
    @ConstructorBinding
    public ApiScopeProperties {
        rateLimit = rateLimit == null ? new RateLimit(true, 20, List.of()) : rateLimit;
        cors = cors == null ? new Cors(List.of()) : cors;
        aiService = aiService == null ? AiService.defaults() : aiService;
        tracing = tracing == null ? Tracing.defaults() : tracing;
        peers = peers == null ? List.of() : List.copyOf(peers);
        peerToken = peerToken == null || peerToken.isBlank() ? null : peerToken.trim();
        index = index == null ? Index.defaults() : index;
        security = security == null ? Security.defaults() : security;
        graph = graph == null ? Graph.defaults() : graph;
    }

    /** Convenience constructor with defaults for everything else. */
    public ApiScopeProperties(boolean enabled, RateLimit rateLimit, Cors cors,
                              String adminToken) {
        this(enabled, rateLimit, cors, adminToken, AiService.defaults(),
                Tracing.defaults(), List.of(), null, Index.defaults(),
                Security.defaults(), Graph.defaults());
    }

    /** Convenience constructor with explicit AI-service settings. */
    public ApiScopeProperties(boolean enabled, RateLimit rateLimit, Cors cors,
                              String adminToken, AiService aiService) {
        this(enabled, rateLimit, cors, adminToken, aiService,
                Tracing.defaults(), List.of(), null, Index.defaults(),
                Security.defaults(), Graph.defaults());
    }

    /**
     * Effective peer list: shared {@code apiscope.peers} wins when non-empty;
     * otherwise the legacy {@code apiscope.tracing.peers} list is honoured.
     */
    public List<String> effectivePeers() {
        return peers.isEmpty() ? tracing.peers() : peers;
    }

    /**
     * Effective peer token: shared {@code apiscope.peer-token} wins when set;
     * otherwise the legacy {@code apiscope.tracing.peer-token} is honoured.
     */
    public String effectivePeerToken() {
        if (peerToken != null) return peerToken;
        String legacy = tracing.peerToken();
        return legacy == null || legacy.isBlank() ? null : legacy.trim();
    }

    @Override
    public String toString() {
        return "ApiScopeProperties[enabled=" + enabled
                + ", adminToken=" + (adminToken == null ? "unset" : "***")
                + ", aiService=" + aiService
                + ", peerCount=" + effectivePeers().size()
                + ", peerToken=" + (effectivePeerToken() == null ? "unset" : "***")
                + ", index=" + index + ", security=" + security
                + ", graph=" + graph + "]";
    }

    /**
     * Connection to the separate Python APIScope AI service — maps to
     * {@code apiscope.ai-service.*}. Java holds no provider configuration
     * or API keys; it only forwards UI settings calls to this service.
     *
     * <p>{@code enabled=false} turns every AI feature off (chat, mock
     * data, model listing, settings, usage, reindex) while scanning,
     * Explorer, API Testing execute, Flow, tracing and graphs keep
     * working. A service that is down or misconfigured degrades the same
     * way and never blocks host startup: document sync retries in the
     * background with exponential backoff
     * ({@code sync-retry-initial-delay-seconds} doubling up to
     * {@code sync-retry-max-delay-seconds};
     * {@code sync-retry-max-attempts=0} keeps retrying until the service
     * answers, so recovery needs no Java restart).</p>
     *
     * <p>{@code token}, when set, is sent as the
     * {@code X-APIScope-AI-Token} header on every call and is never
     * logged or returned. {@code statusTimeoutSeconds} /
     * {@code statusCacheSeconds} keep the polled status endpoint cheap
     * when the service is down.</p>
     */
    public record AiService(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("http://127.0.0.1:8765") @NotBlank String baseUrl,
            String token,
            @DefaultValue("2") @Min(1) @Max(60) int connectTimeoutSeconds,
            @DefaultValue("120") @Min(1) @Max(3600) int readTimeoutSeconds,
            @DefaultValue("300") @Min(1) @Max(3600) int streamTimeoutSeconds,
            @DefaultValue("2") @Min(1) @Max(60) int statusTimeoutSeconds,
            @DefaultValue("5") @Min(0) @Max(3600) int statusCacheSeconds,
            @DefaultValue("5") @Min(1) @Max(3600) int syncRetryInitialDelaySeconds,
            @DefaultValue("60") @Min(1) @Max(86400) int syncRetryMaxDelaySeconds,
            @DefaultValue("0") @Min(0) @Max(100000) int syncRetryMaxAttempts
    ) {
        public AiService {
            baseUrl = baseUrl == null || baseUrl.isBlank()
                    ? "http://127.0.0.1:8765" : stripTrailingSlashes(baseUrl.trim());
            token = token == null || token.isBlank() ? null : token.trim();
            // Direct construction (tests) may pass zeros; normalise to the
            // documented defaults instead of failing on unset values.
            if (connectTimeoutSeconds <= 0) connectTimeoutSeconds = 2;
            if (readTimeoutSeconds <= 0) readTimeoutSeconds = 120;
            if (streamTimeoutSeconds <= 0) streamTimeoutSeconds = 300;
            if (statusTimeoutSeconds <= 0) statusTimeoutSeconds = 2;
            if (statusCacheSeconds < 0) statusCacheSeconds = 5;
            if (syncRetryInitialDelaySeconds <= 0) syncRetryInitialDelaySeconds = 5;
            if (syncRetryMaxDelaySeconds <= 0) syncRetryMaxDelaySeconds = 60;
            if (syncRetryMaxDelaySeconds < syncRetryInitialDelaySeconds) {
                syncRetryMaxDelaySeconds = syncRetryInitialDelaySeconds;
            }
            if (syncRetryMaxAttempts < 0) syncRetryMaxAttempts = 0;
        }

        public static AiService defaults() {
            return new AiService(true, "http://127.0.0.1:8765", null,
                    2, 120, 300, 2, 5, 5, 60, 0);
        }

        /** Copy pointing at another base URL (tests, embedding). */
        public AiService withBaseUrl(String newBaseUrl) {
            return new AiService(enabled, newBaseUrl, token,
                    connectTimeoutSeconds, readTimeoutSeconds,
                    streamTimeoutSeconds, statusTimeoutSeconds,
                    statusCacheSeconds, syncRetryInitialDelaySeconds,
                    syncRetryMaxDelaySeconds, syncRetryMaxAttempts);
        }

        private static String stripTrailingSlashes(String url) {
            int end = url.length();
            while (end > 0 && url.charAt(end - 1) == '/') end--;
            return end == 0 ? url : url.substring(0, end);
        }

        @Override
        public String toString() {
            // Never leak the token or URL userinfo into logs.
            return "AiService[enabled=" + enabled
                    + ", baseUrl=" + stripUserInfo(baseUrl)
                    + ", token=" + (token == null ? "unset" : "***")
                    + ", connectTimeoutSeconds=" + connectTimeoutSeconds
                    + ", readTimeoutSeconds=" + readTimeoutSeconds
                    + ", streamTimeoutSeconds=" + streamTimeoutSeconds
                    + ", statusTimeoutSeconds=" + statusTimeoutSeconds
                    + ", statusCacheSeconds=" + statusCacheSeconds
                    + ", syncRetryInitialDelaySeconds=" + syncRetryInitialDelaySeconds
                    + ", syncRetryMaxDelaySeconds=" + syncRetryMaxDelaySeconds
                    + ", syncRetryMaxAttempts=" + syncRetryMaxAttempts + "]";
        }

        private static String stripUserInfo(String url) {
            if (url == null) return null;
            int schemeEnd = url.indexOf("://");
            if (schemeEnd < 0) return url;
            int authorityStart = schemeEnd + 3;
            int authorityEnd = url.length();
            for (int i = authorityStart; i < url.length(); i++) {
                char c = url.charAt(i);
                if (c == '/' || c == '?' || c == '#') {
                    authorityEnd = i;
                    break;
                }
            }
            int at = url.lastIndexOf('@', authorityEnd - 1);
            return at < authorityStart ? url
                    : url.substring(0, authorityStart) + "***@"
                            + url.substring(at + 1);
        }
    }

    /** Peer endpoint aggregation settings — maps to {@code apiscope.index.*}. */
    public record Index(
            @DefaultValue("300") @Min(0) @Max(86400) int peerRefreshSeconds,
            @DefaultValue("5") @Min(1) @Max(60) int peerTimeoutSeconds,
            @DefaultValue("1024") @Min(16) @Max(16384) int peerMaxResponseKb
    ) {
        public Index {
            if (peerRefreshSeconds < 0) peerRefreshSeconds = 0;
            if (peerTimeoutSeconds <= 0) peerTimeoutSeconds = 5;
            if (peerMaxResponseKb <= 0) peerMaxResponseKb = 1024;
        }
        public static Index defaults() { return new Index(300, 5, 1024); }
    }

    /**
     * Protection settings — maps to {@code apiscope.security.*}.
     * {@code allowRemoteAdmin} is the explicit opt-out that lets remote,
     * unauthenticated callers trigger reindex/mock-data generation. Execute
     * endpoints keep their separate {@code apiscope.flow.allow-remote-access}
     * opt-out. Neither opt-out is implied by the other.
     */
    public record Security(
            @DefaultValue("false") boolean allowRemoteAdmin
    ) {
        public static Security defaults() { return new Security(false); }
    }

    /**
     * Interactive graph settings — maps to {@code apiscope.graph.*}.
     * The Graph view (service topology, live request flow, endpoint
     * traffic, bean dependencies, database schema) is read-only and built
     * from in-memory data the app already retains (spans, traffic buckets,
     * the Spring context, the JPA metamodel); disabling it removes the
     * {@code /apiscope/api/graph/*} endpoints and stops traffic recording.
     * Every cap exists so the graph can never grow unbounded inside a
     * host app; hitting a cap sets a {@code truncated} flag in responses
     * instead of failing.
     */
    public record Graph(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("60") @Min(1) @Max(10080) int topologyWindowMinutes,
            List<Integer> topologyWindowOptionsMinutes,
            @DefaultValue("5") @Min(1) @Max(300) int refreshSeconds,
            @DefaultValue("200") @Min(10) @Max(5000) int maxNodes,
            @DefaultValue("10") @Min(1) @Max(3600) int trafficBucketSeconds,
            @DefaultValue("180") @Min(1) @Max(10000) int trafficRetentionBuckets,
            @DefaultValue("500") @Min(1) @Max(10000) int trafficMaxEndpoints,
            @DefaultValue("300") @Min(10) @Max(5000) int maxBeans,
            @DefaultValue("20") @Min(1) @Max(200) int recentTracesLimit,
            @DefaultValue("true") boolean recordAllRequests
    ) {
        // @ConstructorBinding: with the compatibility constructor below,
        // Boot cannot infer which constructor binds apiscope.graph.*.
        @ConstructorBinding
        public Graph {
            topologyWindowOptionsMinutes =
                    topologyWindowOptionsMinutes == null
                            || topologyWindowOptionsMinutes.isEmpty()
                            ? List.of(5, 15, 60, 360)
                            : topologyWindowOptionsMinutes.stream()
                                    .filter(option -> option != null && option > 0)
                                    .distinct().sorted().toList();
            if (topologyWindowOptionsMinutes.isEmpty()) {
                topologyWindowOptionsMinutes = List.of(60);
            }
            // Direct construction (tests) may pass zeros; normalise to the
            // documented defaults instead of failing on unset values.
            if (topologyWindowMinutes <= 0) topologyWindowMinutes = 60;
            if (refreshSeconds <= 0) refreshSeconds = 5;
            if (maxNodes <= 0) maxNodes = 200;
            if (trafficBucketSeconds <= 0) trafficBucketSeconds = 10;
            if (trafficRetentionBuckets <= 0) trafficRetentionBuckets = 180;
            if (trafficMaxEndpoints <= 0) trafficMaxEndpoints = 500;
            if (maxBeans <= 0) maxBeans = 300;
            if (recentTracesLimit <= 0) recentTracesLimit = 20;
        }

        /** Compatibility constructor predating {@code record-all-requests}. */
        public Graph(boolean enabled, int topologyWindowMinutes,
                     List<Integer> topologyWindowOptionsMinutes, int refreshSeconds,
                     int maxNodes, int trafficBucketSeconds,
                     int trafficRetentionBuckets, int trafficMaxEndpoints,
                     int maxBeans, int recentTracesLimit) {
            this(enabled, topologyWindowMinutes, topologyWindowOptionsMinutes,
                    refreshSeconds, maxNodes, trafficBucketSeconds,
                    trafficRetentionBuckets, trafficMaxEndpoints, maxBeans,
                    recentTracesLimit, true);
        }

        public static Graph defaults() {
            return new Graph(true, 60, List.of(5, 15, 60, 360), 5, 200,
                    10, 180, 500, 300, 20, true);
        }
    }

    /**
     * Distributed tracing settings — maps to {@code apiscope.tracing.*}.
     * Implemented by the flow module; core binds the same properties only
     * so the status endpoint can report them (peer URLs and the peer token
     * are never returned). Tracing is opt-in.
     */
    public record Tracing(
            @DefaultValue("false") boolean enabled,
            String serviceName,
            List<String> peers,
            String peerToken,
            @DefaultValue("1.0") double samplingRatio,
            @DefaultValue("10000") @Min(100) @Max(1000000) int maxSpans,
            @DefaultValue("2") @Min(1) @Max(30) int peerTimeoutSeconds
    ) {
        public Tracing {
            peers = peers == null ? List.of() : List.copyOf(peers);
            if (!(samplingRatio >= 0.0 && samplingRatio <= 1.0)) {
                throw new IllegalArgumentException(
                        "apiscope.tracing.sampling-ratio must be between 0 and 1");
            }
        }

        public static Tracing defaults() {
            return new Tracing(false, null, List.of(), null, 1.0, 10000, 2);
        }

        @Override
        public String toString() {
            return "Tracing[enabled=" + enabled + ", serviceName=" + serviceName
                    + ", peerCount=" + peers.size()
                    + ", peerToken=" + (peerToken == null ? "unset" : "***")
                    + ", samplingRatio=" + samplingRatio + ", maxSpans=" + maxSpans
                    + ", peerTimeoutSeconds=" + peerTimeoutSeconds + "]";
        }
    }

    /**
     * CORS settings — maps to {@code apiscope.cors.*}. Empty by default:
     * the bundled UI is same-origin, so cross-origin access is opt-in via
     * an explicit allowlist (never a wildcard, never with credentials).
     */
    public record Cors(
            List<String> allowedOrigins
    ) {
        public Cors {
            allowedOrigins = allowedOrigins == null ? List.of() : List.copyOf(allowedOrigins);
        }
    }

    /**
     * Per-IP rate limit settings — maps to {@code apiscope.rate-limit.*}.
     *
     * <p>{@code trustedProxies} lists the exact remote addresses (no CIDR ranges)
     * whose {@code X-Forwarded-For} header may be trusted when resolving the
     * client IP. It defaults to empty, meaning the header is never trusted and
     * the socket remote address is always used — a directly connecting client
     * cannot spoof its way into a fresh rate-limit bucket.</p>
     */
    public record RateLimit(
            @DefaultValue("true")   boolean enabled,
            @DefaultValue("20")     @Min(1) @Max(10000) int requestsPerMinute,
            List<String>            trustedProxies
    ) {
        public RateLimit {
            trustedProxies = trustedProxies == null ? List.of() : List.copyOf(trustedProxies);
        }
    }
}
