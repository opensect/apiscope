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
 * <pre>
 * apiscope.enabled=true
 * apiscope.top-k=5                          # 1-50
 * apiscope.system-prompt=...{context}...    # optional; must contain {context}
 * apiscope.vector-store-path=./apiscope-vector-store.json
 * apiscope.rate-limit.enabled=true
 * apiscope.rate-limit.requests-per-minute=20
 * apiscope.rate-limit.trusted-proxies=10.0.0.1,10.0.0.2  # optional; empty = never trust X-Forwarded-For
 * apiscope.cors.allowed-origins=            # empty = same-origin only (default);
 *                                           # list origins explicitly for a dev UI,
 *                                           # e.g. http://localhost:5173
 * apiscope.admin-token=...                  # optional; when set, POST /admin/reindex requires
 *                                           # a matching X-ApiScope-Admin-Token header
 * apiscope.llm.provider=groq                # optional; ollama|openai|groq|gemini.
 *                                           # Unset = use the host app's own ChatClient.Builder
 *                                           # + EmbeddingModel beans (original behaviour)
 * apiscope.llm.embedding-provider=ollama    # optional; defaults to the chat provider, except
 *                                           # groq (no embeddings API) which defaults to ollama
 * apiscope.llm.api-key=...                  # optional; or GROQ_API_KEY / GEMINI_API_KEY /
 *                                           # OPENAI_API_KEY environment variable
 * apiscope.llm.embedding-api-key=...        # optional; defaults to the embedding provider's
 *                                           # env var, then api-key if same provider
 * apiscope.llm.chat-model=...               # optional; provider default otherwise
 * apiscope.llm.embedding-model=...          # optional; provider default otherwise
 * apiscope.llm.base-url=...                 # optional; provider default otherwise
 * apiscope.llm.embedding-base-url=...       # optional; defaults to base-url if same provider
 * apiscope.llm.models-timeout-seconds=10    # list-models call timeout (GET /apiscope/api/llm/models)
 * apiscope.llm.models-page-size=100         # list-models page size where the provider pages (max 1000)
 * apiscope.llm.runtime-config-enabled=true  # allow LLM provider/model/key to be set from the UI at runtime
 * apiscope.llm.usage-max-entries=100        # max provider/model/capability combos tracked for LLM usage
 * apiscope.retrieval.candidate-pool-size=20 # hybrid-search candidates before reranking
 * apiscope.retrieval.min-score=0.15         # below this, chat says "not found"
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
        @DefaultValue("5")   @Min(1) @Max(50)             int       topK,
        String                                             systemPrompt,
        @DefaultValue("./apiscope-vector-store.json")
        @NotBlank                                          String    vectorStorePath,
        @DefaultValue @Valid                               RateLimit rateLimit,
        @DefaultValue @Valid                               Cors      cors,
        String                                             adminToken,
        @DefaultValue @Valid                               Llm       llm,
        @DefaultValue @Valid                               Retrieval retrieval,
        @DefaultValue @Valid                               Tracing   tracing,
        List<String>                                       peers,
        String                                             peerToken,
        @DefaultValue @Valid                               Index     index,
        @DefaultValue @Valid                               Security  security,
        @DefaultValue @Valid                               Graph     graph
) {

    // @ConstructorBinding: with the compatibility constructors below, Boot
    // cannot infer which constructor binds apiscope.* and would fall back
    // to a (nonexistent) default constructor, failing context startup.
    @ConstructorBinding
    public ApiScopeProperties {
        llm = llm == null ? Llm.none() : llm;
        retrieval = retrieval == null ? Retrieval.defaults() : retrieval;
        tracing = tracing == null ? Tracing.defaults() : tracing;
        peers = peers == null ? List.of() : List.copyOf(peers);
        peerToken = peerToken == null || peerToken.isBlank() ? null : peerToken.trim();
        index = index == null ? Index.defaults() : index;
        security = security == null ? Security.defaults() : security;
        graph = graph == null ? Graph.defaults() : graph;
    }

    /** Compatibility constructor predating {@code apiscope.graph.*}. */
    public ApiScopeProperties(boolean enabled, int topK, String systemPrompt,
                                 String vectorStorePath, RateLimit rateLimit, Cors cors,
                                 String adminToken, Llm llm, Retrieval retrieval,
                                 Tracing tracing, List<String> peers, String peerToken,
                                 Index index, Security security) {
        this(enabled, topK, systemPrompt, vectorStorePath, rateLimit, cors, adminToken,
                llm, retrieval, tracing, peers, peerToken, index, security,
                Graph.defaults());
    }

    /** Compatibility constructor predating shared peers/index/security settings. */
    public ApiScopeProperties(boolean enabled, int topK, String systemPrompt,
                                 String vectorStorePath, RateLimit rateLimit, Cors cors,
                                 String adminToken, Llm llm, Retrieval retrieval,
                                 Tracing tracing) {
        this(enabled, topK, systemPrompt, vectorStorePath, rateLimit, cors, adminToken,
                llm, retrieval, tracing, List.of(), null, Index.defaults(),
                Security.defaults());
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
        return "ApiScopeProperties[enabled=" + enabled + ", topK=" + topK
                + ", vectorStorePath=" + vectorStorePath
                + ", adminToken=" + (adminToken == null ? "unset" : "***")
                + ", peerCount=" + effectivePeers().size()
                + ", peerToken=" + (effectivePeerToken() == null ? "unset" : "***")
                + ", index=" + index + ", security=" + security
                + ", graph=" + graph + "]";
    }


    /** Compatibility constructor predating {@code apiscope.tracing.*}. */
    public ApiScopeProperties(boolean enabled, int topK, String systemPrompt,
                                 String vectorStorePath, RateLimit rateLimit, Cors cors,
                                 String adminToken, Llm llm, Retrieval retrieval) {
        this(enabled, topK, systemPrompt, vectorStorePath, rateLimit, cors, adminToken,
                llm, retrieval, Tracing.defaults());
    }

    /** Compatibility constructor predating {@code apiscope.retrieval.*}. */
    public ApiScopeProperties(boolean enabled, int topK, String systemPrompt,
                                 String vectorStorePath, RateLimit rateLimit, Cors cors,
                                 String adminToken, Llm llm) {
        this(enabled, topK, systemPrompt, vectorStorePath, rateLimit, cors, adminToken,
                llm, Retrieval.defaults());
    }

    /** Compatibility constructor for callers predating {@code apiscope.llm.*}. */
    public ApiScopeProperties(boolean enabled, int topK, String systemPrompt,
                                 String vectorStorePath, RateLimit rateLimit, Cors cors,
                                 String adminToken) {
        this(enabled, topK, systemPrompt, vectorStorePath, rateLimit, cors, adminToken,
                Llm.none());
    }

    /**
     * LLM provider selection — maps to {@code apiscope.llm.*}.
     *
     * <p>All values are optional and deliberately unvalidated here: an
     * unknown provider or a missing API key must degrade to "AI chat not
     * configured" with a clear warning, never crash the host app at startup.
     * Resolution (defaults, embedding pairing, environment-variable key
     * fallback) lives in {@code com.apiscope.core.llm.LlmSettings}. API keys
     * are never logged or returned by any endpoint.</p>
     *
     * <p>Blank values normalise to {@code null}; provider names are
     * lower-cased so {@code Groq} and {@code groq} are equivalent.</p>
     */
    public record Llm(
            String provider,
            String embeddingProvider,
            String apiKey,
            String embeddingApiKey,
            String chatModel,
            String embeddingModel,
            String baseUrl,
            String embeddingBaseUrl,
            @DefaultValue("10") @Min(1) @Max(120) int modelsTimeoutSeconds,
            @DefaultValue("100") @Min(1) @Max(1000) int modelsPageSize,
            @DefaultValue("true") boolean runtimeConfigEnabled,
            @DefaultValue("100") @Min(1) @Max(10000) int usageMaxEntries
    ) {
        // @ConstructorBinding: with the compatibility constructor below,
        // Boot cannot infer which constructor binds apiscope.llm.*.
        @ConstructorBinding
        public Llm {
            provider          = normaliseProvider(provider);
            embeddingProvider = normaliseProvider(embeddingProvider);
            apiKey            = blankToNull(apiKey);
            embeddingApiKey   = blankToNull(embeddingApiKey);
            chatModel         = blankToNull(chatModel);
            embeddingModel    = blankToNull(embeddingModel);
            baseUrl           = blankToNull(baseUrl);
            embeddingBaseUrl  = blankToNull(embeddingBaseUrl);
            // Direct construction (tests, Llm.none()) passes 0 for the
            // model-listing settings; normalise to the documented defaults
            // instead of failing validation on a value nobody set.
            if (modelsTimeoutSeconds <= 0) modelsTimeoutSeconds = 10;
            if (modelsPageSize <= 0) modelsPageSize = 100;
            if (usageMaxEntries <= 0) usageMaxEntries = 100;
        }

        /** Compatibility constructor predating the model-listing settings. */
        public Llm(String provider, String embeddingProvider, String apiKey,
                   String embeddingApiKey, String chatModel, String embeddingModel,
                   String baseUrl, String embeddingBaseUrl) {
            this(provider, embeddingProvider, apiKey, embeddingApiKey, chatModel,
                    embeddingModel, baseUrl, embeddingBaseUrl, 10, 100, true, 100);
        }

        /** Compatibility constructor predating runtime LLM configuration. */
        public Llm(String provider, String embeddingProvider, String apiKey,
                   String embeddingApiKey, String chatModel, String embeddingModel,
                   String baseUrl, String embeddingBaseUrl,
                   int modelsTimeoutSeconds, int modelsPageSize) {
            this(provider, embeddingProvider, apiKey, embeddingApiKey, chatModel,
                    embeddingModel, baseUrl, embeddingBaseUrl,
                    modelsTimeoutSeconds, modelsPageSize, true, 100);
        }

        /** No provider selected: host-provided chat/embedding beans are used. */
        public static Llm none() {
            return new Llm(null, null, null, null, null, null, null, null);
        }

        private static String normaliseProvider(String value) {
            String trimmed = blankToNull(value);
            return trimmed == null ? null : trimmed.toLowerCase(java.util.Locale.ROOT);
        }

        private static String blankToNull(String value) {
            if (value == null) return null;
            String trimmed = value.trim();
            return trimmed.isEmpty() ? null : trimmed;
        }

        @Override
        public String toString() {
            // Never leak API keys or URL userinfo into logs.
            return "Llm[provider=" + provider
                    + ", embeddingProvider=" + embeddingProvider
                    + ", apiKey=" + (apiKey == null ? "unset" : "***")
                    + ", embeddingApiKey="
                    + (embeddingApiKey == null ? "unset" : "***")
                    + ", chatModel=" + chatModel
                    + ", embeddingModel=" + embeddingModel
                    + ", baseUrl=" + stripUserInfo(baseUrl)
                    + ", embeddingBaseUrl=" + stripUserInfo(embeddingBaseUrl)
                    + ", modelsTimeoutSeconds=" + modelsTimeoutSeconds
                    + ", modelsPageSize=" + modelsPageSize
                    + ", runtimeConfigEnabled=" + runtimeConfigEnabled
                    + ", usageMaxEntries=" + usageMaxEntries + "]";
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
     * Hybrid retrieval settings — maps to {@code apiscope.retrieval.*}.
     * {@code candidatePoolSize} endpoints are gathered from keyword +
     * vector search, reranked, and the best {@code apiscope.top-k} are
     * passed to the LLM. Candidates scoring below {@code minScore}
     * (0-1, after fusion/reranking) are dropped; when none survive, chat
     * answers "not found in the scanned APIs" instead of guessing.
     */
    public record Retrieval(
            @DefaultValue("20") @Min(1) @Max(200) int candidatePoolSize,
            @DefaultValue("0.15") double minScore
    ) {
        public Retrieval {
            if (!(minScore >= 0.0 && minScore <= 1.0)) {
                throw new IllegalArgumentException(
                        "apiscope.retrieval.min-score must be between 0 and 1");
            }
        }

        public static Retrieval defaults() {
            return new Retrieval(20, 0.15);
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
