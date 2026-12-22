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
 * apiscope.ai-service.mode=embedded         # embedded (default) | external | disabled
 * apiscope.ai-service.base-url=http://127.0.0.1:8765 # external mode only
 * apiscope.ai-service.token=...             # external mode; sent as X-APIScope-AI-Token
 * apiscope.ai-service.embedded.lazy=false   # true = start on first AI use
 * apiscope.ai-service.embedded.python-executable= # optional Python 3.11+ path/name
 * apiscope.ai-service.embedded.cache-dir=   # optional extracted-bundle cache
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
 * apiscope.ui.root-redirect-enabled=true     # false = do not redirect / to /apiscope/
 * apiscope.security.max-request-body-kb=4096 # POST body cap for /apiscope/api/**
 * apiscope.ai-service.max-response-kb=4096   # AI-service JSON response cap
 * apiscope.ai-service.max-stream-response-kb=16384 # streaming chat response cap
 * apiscope.ai-service.sync-max-documents=10000
 * apiscope.ai-service.sync-max-document-text-chars=100000
 * apiscope.index.peer-fetch-deadline-seconds=0 # 0 = peer-timeout-seconds
 * apiscope.rate-limit.max-buckets=10000     # per-IP buckets tracked
 * apiscope.graph.traffic-max-samples-per-bucket=128
 * apiscope.graph.traffic-max-total-buckets=25000
 * apiscope.graph.traffic-max-total-samples=250000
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
        String                                             peerProxy,
        List<String>                                       peerNoProxy,
        @DefaultValue @Valid                               Index     index,
        @DefaultValue @Valid                               Security  security,
        @DefaultValue @Valid                               Graph     graph,
        @DefaultValue @Valid                               Ui        ui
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
        peerProxy = validProxyUrl(peerProxy);
        peerNoProxy = peerNoProxy == null ? List.of()
                : peerNoProxy.stream()
                        .filter(entry -> entry != null && !entry.isBlank())
                        .map(String::trim).toList();
        index = index == null ? Index.defaults() : index;
        security = security == null ? Security.defaults() : security;
        graph = graph == null ? Graph.defaults() : graph;
        ui = ui == null ? Ui.defaults() : ui;
    }

    /** Convenience constructor with defaults for everything else. */
    public ApiScopeProperties(boolean enabled, RateLimit rateLimit, Cors cors,
                              String adminToken) {
        this(enabled, rateLimit, cors, adminToken, AiService.defaults(),
                Tracing.defaults(), List.of(), null, null, List.of(),
                Index.defaults(), Security.defaults(), Graph.defaults(),
                Ui.defaults());
    }

    /** Convenience constructor with explicit AI-service settings. */
    public ApiScopeProperties(boolean enabled, RateLimit rateLimit, Cors cors,
                              String adminToken, AiService aiService) {
        this(enabled, rateLimit, cors, adminToken, aiService,
                Tracing.defaults(), List.of(), null, null, List.of(),
                Index.defaults(), Security.defaults(), Graph.defaults(),
                Ui.defaults());
    }

    /** Compatibility constructor predating {@code apiscope.ui.*}. */
    public ApiScopeProperties(boolean enabled, RateLimit rateLimit, Cors cors,
                              String adminToken, AiService aiService,
                              Tracing tracing, List<String> peers,
                              String peerToken, Index index,
                              Security security, Graph graph) {
        this(enabled, rateLimit, cors, adminToken, aiService, tracing,
                peers, peerToken, null, List.of(), index, security, graph,
                Ui.defaults());
    }

    /** Compatibility constructor predating peer proxy settings. */
    public ApiScopeProperties(boolean enabled, RateLimit rateLimit, Cors cors,
                              String adminToken, AiService aiService,
                              Tracing tracing, List<String> peers,
                              String peerToken, Index index,
                              Security security, Graph graph, Ui ui) {
        this(enabled, rateLimit, cors, adminToken, aiService, tracing,
                peers, peerToken, null, List.of(), index, security, graph,
                ui);
    }

    /**
     * A peer proxy must be a plain http(s) URL with a host and no
     * credentials: proxy credentials are not supported (they could
     * leak to the peer origin), so a URL carrying userinfo is
     * rejected rather than silently used. Invalid values become
     * unset; peer calls then use the environment proxy settings.
     */
    public static String validProxyUrl(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            java.net.URI uri = java.net.URI.create(value.trim());
            String scheme = uri.getScheme();
            int port = uri.getPort();
            boolean ok = ("http".equalsIgnoreCase(scheme)
                    || "https".equalsIgnoreCase(scheme))
                    && uri.getHost() != null && uri.getUserInfo() == null
                    && uri.getRawQuery() == null
                    && uri.getRawFragment() == null
                    // -1 = no port written (scheme default applies);
                    // anything else must be a real TCP port, or the
                    // proxy address construction would fail later.
                    && (port == -1 || (port >= 1 && port <= 65535));
            return ok ? value.trim() : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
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
                + ", peerProxy=" + (peerProxy == null ? "unset" : "set")
                + ", index=" + index + ", security=" + security
                + ", graph=" + graph + ", ui=" + ui + "]";
    }

    /**
     * Bundled-UI settings — maps to {@code apiscope.ui.*}.
     * {@code rootRedirectEnabled} (default true, the historical
     * behaviour) redirects {@code /} to {@code /apiscope/}; set it to
     * false when the host app owns {@code /} itself. The
     * {@code /apiscope} redirect and the UI itself are unaffected.
     */
    public record Ui(
            @DefaultValue("true") boolean rootRedirectEnabled
    ) {
        public static Ui defaults() { return new Ui(true); }
    }

    /**
     * Connection to the Python APIScope AI service — maps to
     * {@code apiscope.ai-service.*}. Java holds no provider configuration
     * or API keys; it only forwards UI settings calls to this service.
     *
     * <p>{@code mode=embedded} (the default for a pom-only user) launches
     * the Python service bundled in the starter JAR as a loopback child
     * process with a random per-launch token. {@code mode=external} uses
     * {@code base-url}/{@code token} exactly as before and is the
     * recommended production shape. {@code mode=disabled} (or
     * {@code enabled=false}) turns AI features off while scanning,
     * Explorer, API Testing execute, Flow, tracing and graphs keep
     * working. For migration, an explicitly non-default {@code base-url}
     * or a configured token with no mode set is treated as external.</p>
     *
     * <p>A service that is down, starting or misconfigured never blocks
     * host startup: embedded startup and document sync run in the
     * background, sync retries with exponential backoff, and recovery
     * needs no Java restart. Tokens are never logged or returned.</p>
     */
    public record AiService(
            @DefaultValue("true") boolean enabled,
            Mode mode,
            @DefaultValue("http://127.0.0.1:8765") @NotBlank String baseUrl,
            String token,
            @DefaultValue @Valid Embedded embedded,
            @DefaultValue @Valid Resilience resilience,
            @DefaultValue("2") @Min(1) @Max(60) int connectTimeoutSeconds,
            @DefaultValue("120") @Min(1) @Max(3600) int readTimeoutSeconds,
            @DefaultValue("300") @Min(1) @Max(3600) int streamTimeoutSeconds,
            @DefaultValue("2") @Min(1) @Max(60) int statusTimeoutSeconds,
            @DefaultValue("5") @Min(0) @Max(3600) int statusCacheSeconds,
            @DefaultValue("5") @Min(1) @Max(3600) int syncRetryInitialDelaySeconds,
            @DefaultValue("60") @Min(1) @Max(86400) int syncRetryMaxDelaySeconds,
            @DefaultValue("0") @Min(0) @Max(100000) int syncRetryMaxAttempts,
            @DefaultValue("4096") @Min(16) @Max(262144) int maxResponseKb,
            @DefaultValue("16384") @Min(16) @Max(1048576) int maxStreamResponseKb,
            @DefaultValue("10000") @Min(1) @Max(1000000) int syncMaxDocuments,
            @DefaultValue("100000") @Min(100) @Max(10000000) int syncMaxDocumentTextChars
    ) {
        public static final String DEFAULT_BASE_URL = "http://127.0.0.1:8765";

        @ConstructorBinding
        public AiService {
            baseUrl = baseUrl == null || baseUrl.isBlank()
                    ? DEFAULT_BASE_URL : stripTrailingSlashes(baseUrl.trim());
            token = token == null || token.isBlank() ? null : token.trim();
            embedded = embedded == null ? Embedded.defaults() : embedded;
            resilience = resilience == null ? Resilience.defaults() : resilience;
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
            if (maxResponseKb <= 0) maxResponseKb = 4096;
            if (maxStreamResponseKb <= 0) maxStreamResponseKb = 16384;
            if (syncMaxDocuments <= 0) syncMaxDocuments = 10000;
            if (syncMaxDocumentTextChars <= 0) {
                syncMaxDocumentTextChars = 100000;
            }
            // Defence in depth: clamp to the @Max bounds even when
            // constructed directly (no Bean Validation). In
            // particular maxResponseKb/maxStreamResponseKb are
            // multiplied by 1024 into int byte caps, so an unclamped
            // huge value would overflow into a negative cap.
            connectTimeoutSeconds = Math.min(connectTimeoutSeconds, 60);
            readTimeoutSeconds = Math.min(readTimeoutSeconds, 3600);
            streamTimeoutSeconds = Math.min(streamTimeoutSeconds, 3600);
            statusTimeoutSeconds = Math.min(statusTimeoutSeconds, 60);
            statusCacheSeconds = Math.min(statusCacheSeconds, 3600);
            syncRetryInitialDelaySeconds =
                    Math.min(syncRetryInitialDelaySeconds, 3600);
            syncRetryMaxDelaySeconds =
                    Math.min(syncRetryMaxDelaySeconds, 86400);
            syncRetryMaxAttempts = Math.min(syncRetryMaxAttempts, 100000);
            maxResponseKb = Math.min(maxResponseKb, 262144);
            maxStreamResponseKb = Math.min(maxStreamResponseKb, 1048576);
            syncMaxDocuments = Math.min(syncMaxDocuments, 1000000);
            syncMaxDocumentTextChars =
                    Math.min(syncMaxDocumentTextChars, 10000000);
        }

        /** Compatibility constructor predating the response/sync caps. */
        public AiService(boolean enabled, Mode mode, String baseUrl,
                         String token, Embedded embedded,
                         Resilience resilience, int connectTimeoutSeconds,
                         int readTimeoutSeconds, int streamTimeoutSeconds,
                         int statusTimeoutSeconds, int statusCacheSeconds,
                         int syncRetryInitialDelaySeconds,
                         int syncRetryMaxDelaySeconds,
                         int syncRetryMaxAttempts) {
            this(enabled, mode, baseUrl, token, embedded, resilience,
                    connectTimeoutSeconds, readTimeoutSeconds,
                    streamTimeoutSeconds, statusTimeoutSeconds,
                    statusCacheSeconds, syncRetryInitialDelaySeconds,
                    syncRetryMaxDelaySeconds, syncRetryMaxAttempts,
                    4096, 16384, 10000, 100000);
        }

        /** Compatibility constructor predating embedded mode/resilience. */
        public AiService(boolean enabled, String baseUrl, String token,
                         int connectTimeoutSeconds, int readTimeoutSeconds,
                         int streamTimeoutSeconds, int statusTimeoutSeconds,
                         int statusCacheSeconds,
                         int syncRetryInitialDelaySeconds,
                         int syncRetryMaxDelaySeconds,
                         int syncRetryMaxAttempts) {
            this(enabled, null, baseUrl, token, Embedded.defaults(),
                    Resilience.defaults(), connectTimeoutSeconds,
                    readTimeoutSeconds, streamTimeoutSeconds,
                    statusTimeoutSeconds, statusCacheSeconds,
                    syncRetryInitialDelaySeconds, syncRetryMaxDelaySeconds,
                    syncRetryMaxAttempts);
        }

        public static AiService defaults() {
            return new AiService(true, null, DEFAULT_BASE_URL, null,
                    Embedded.defaults(), Resilience.defaults(),
                    2, 120, 300, 2, 5, 5, 60, 0,
                    4096, 16384, 10000, 100000);
        }

        /** Effective mode after enabled/migration rules. */
        public Mode effectiveMode() {
            if (!enabled || mode == Mode.DISABLED) return Mode.DISABLED;
            if (mode != null) return mode;
            boolean externalConfigured = token != null
                    || !DEFAULT_BASE_URL.equals(baseUrl);
            return externalConfigured ? Mode.EXTERNAL : Mode.EMBEDDED;
        }

        public boolean aiEnabled() {
            return effectiveMode() != Mode.DISABLED;
        }

        /** Copy pointing at another base URL (tests, external mode). */
        public AiService withBaseUrl(String newBaseUrl) {
            return new AiService(enabled, mode, newBaseUrl, token, embedded,
                    resilience, connectTimeoutSeconds, readTimeoutSeconds,
                    streamTimeoutSeconds, statusTimeoutSeconds,
                    statusCacheSeconds, syncRetryInitialDelaySeconds,
                    syncRetryMaxDelaySeconds, syncRetryMaxAttempts,
                    maxResponseKb, maxStreamResponseKb, syncMaxDocuments,
                    syncMaxDocumentTextChars);
        }

        private static String stripTrailingSlashes(String url) {
            int end = url.length();
            while (end > 0 && url.charAt(end - 1) == '/') end--;
            return end == 0 ? url : url.substring(0, end);
        }

        @Override
        public String toString() {
            return "AiService[enabled=" + enabled
                    + ", mode=" + effectiveMode().name().toLowerCase()
                    + ", baseUrl=" + stripUserInfo(baseUrl)
                    + ", token=" + (token == null ? "unset" : "***")
                    + ", embedded=" + embedded
                    + ", resilience=" + resilience
                    + ", connectTimeoutSeconds=" + connectTimeoutSeconds
                    + ", readTimeoutSeconds=" + readTimeoutSeconds
                    + ", streamTimeoutSeconds=" + streamTimeoutSeconds
                    + ", statusTimeoutSeconds=" + statusTimeoutSeconds
                    + ", statusCacheSeconds=" + statusCacheSeconds
                    + ", syncRetryInitialDelaySeconds=" + syncRetryInitialDelaySeconds
                    + ", syncRetryMaxDelaySeconds=" + syncRetryMaxDelaySeconds
                    + ", syncRetryMaxAttempts=" + syncRetryMaxAttempts
                    + ", maxResponseKb=" + maxResponseKb
                    + ", maxStreamResponseKb=" + maxStreamResponseKb
                    + ", syncMaxDocuments=" + syncMaxDocuments
                    + ", syncMaxDocumentTextChars="
                    + syncMaxDocumentTextChars + "]";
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

        /** How Java obtains the Python AI service. */
        public enum Mode {
            EMBEDDED, EXTERNAL, DISABLED;

            public String wireName() {
                return name().toLowerCase();
            }
        }

        /**
         * Embedded child-process settings —
         * {@code apiscope.ai-service.embedded.*}. The bundled zipapp
         * contains the service source; its dependencies (sqlite-vec,
         * uvicorn, httpx) include native wheels, so they are pip-installed
         * once into a cache venv keyed by requirements hash + Python
         * version and reused across starts and code upgrades.
         * {@code installDependencies=false} skips that for
         * pre-provisioned environments where the system Python already
         * has the dependencies.
         */
        public record Embedded(
                @DefaultValue("false") boolean lazy,
                String cacheDir,
                String pythonExecutable,
                @DefaultValue("0") @Min(0) @Max(65535) int port,
                @DefaultValue("true") boolean installDependencies,
                @DefaultValue("600") @Min(1) @Max(3600) int startupTimeoutSeconds,
                @DefaultValue("50") @Min(5) @Max(5000) int healthPollInitialMillis,
                @DefaultValue("1000") @Min(10) @Max(60000) int healthPollMaxMillis,
                @DefaultValue("3") @Min(0) @Max(100) int restartMaxAttempts,
                @DefaultValue("1") @Min(0) @Max(3600) int restartInitialDelaySeconds,
                @DefaultValue("30") @Min(0) @Max(86400) int restartMaxDelaySeconds,
                @DefaultValue("5") @Min(0) @Max(300) int shutdownTimeoutSeconds,
                @DefaultValue("2000") @Min(100) @Max(100000) int maxLogLineLength,
                @DefaultValue("2") @Min(1) @Max(60) int healthProbeTimeoutSeconds,
                @DefaultValue("60") @Min(0) @Max(86400) int restartStableResetSeconds,
                @DefaultValue("300") @Min(1) @Max(3600) int fileLockTimeoutSeconds,
                @DefaultValue("100") @Min(1) @Max(100000) int maxLogLinesPerSecond,
                String pipIndexUrl,
                String pipExtraIndexUrl,
                String pipTrustedHost,
                String pipCert,
                String pipProxy,
                String wheelhouseDir,
                @DefaultValue("false") boolean offline
        ) {
            @ConstructorBinding
            public Embedded {
                cacheDir = blankToNull(cacheDir);
                pythonExecutable = blankToNull(pythonExecutable);
                if (port < 0 || port > 65535) port = 0;
                if (startupTimeoutSeconds <= 0) startupTimeoutSeconds = 600;
                if (healthPollInitialMillis <= 0) healthPollInitialMillis = 50;
                if (healthPollMaxMillis <= 0) healthPollMaxMillis = 1000;
                if (healthPollMaxMillis < healthPollInitialMillis) {
                    healthPollMaxMillis = healthPollInitialMillis;
                }
                if (restartMaxAttempts < 0) restartMaxAttempts = 0;
                if (restartInitialDelaySeconds < 0) restartInitialDelaySeconds = 1;
                if (restartMaxDelaySeconds < 0) restartMaxDelaySeconds = 30;
                if (restartMaxDelaySeconds < restartInitialDelaySeconds) {
                    restartMaxDelaySeconds = restartInitialDelaySeconds;
                }
                if (shutdownTimeoutSeconds < 0) shutdownTimeoutSeconds = 5;
                if (maxLogLineLength <= 0) maxLogLineLength = 2000;
                if (healthProbeTimeoutSeconds <= 0) {
                    healthProbeTimeoutSeconds = 2;
                }
                if (restartStableResetSeconds < 0) {
                    restartStableResetSeconds = 60;
                }
                if (fileLockTimeoutSeconds <= 0) {
                    fileLockTimeoutSeconds = 300;
                }
                if (maxLogLinesPerSecond <= 0) maxLogLinesPerSecond = 100;
                // Clamp to the @Max bounds (defence in depth for
                // direct construction without Bean Validation).
                startupTimeoutSeconds =
                        Math.min(startupTimeoutSeconds, 3600);
                healthPollInitialMillis =
                        Math.min(healthPollInitialMillis, 5000);
                healthPollMaxMillis = Math.min(healthPollMaxMillis, 60000);
                restartMaxAttempts = Math.min(restartMaxAttempts, 100);
                restartInitialDelaySeconds =
                        Math.min(restartInitialDelaySeconds, 3600);
                restartMaxDelaySeconds =
                        Math.min(restartMaxDelaySeconds, 86400);
                shutdownTimeoutSeconds =
                        Math.min(shutdownTimeoutSeconds, 300);
                maxLogLineLength = Math.min(maxLogLineLength, 100000);
                healthProbeTimeoutSeconds =
                        Math.min(healthProbeTimeoutSeconds, 60);
                restartStableResetSeconds =
                        Math.min(restartStableResetSeconds, 86400);
                fileLockTimeoutSeconds =
                        Math.min(fileLockTimeoutSeconds, 3600);
                maxLogLinesPerSecond =
                        Math.min(maxLogLinesPerSecond, 100000);
                pipIndexUrl = validIndexUrl(pipIndexUrl);
                pipExtraIndexUrl = validIndexUrl(pipExtraIndexUrl);
                pipTrustedHost = blankToNull(pipTrustedHost);
                pipCert = blankToNull(pipCert);
                pipProxy = blankToNull(pipProxy);
                wheelhouseDir = blankToNull(wheelhouseDir);
            }

            /** pip index URLs must be http(s); anything else is unset. */
            private static String validIndexUrl(String value) {
                String trimmed = blankToNull(value);
                if (trimmed == null) return null;
                try {
                    String scheme = java.net.URI.create(trimmed).getScheme();
                    return "http".equalsIgnoreCase(scheme)
                            || "https".equalsIgnoreCase(scheme)
                            ? trimmed : null;
                } catch (IllegalArgumentException ex) {
                    return null;
                }
            }

            @Override
            public String toString() {
                // pip index/proxy URLs may carry credentials; never
                // print them, only whether they are set.
                return "Embedded[lazy=" + lazy
                        + ", cacheDir=" + cacheDir
                        + ", pythonExecutable=" + pythonExecutable
                        + ", port=" + port
                        + ", installDependencies=" + installDependencies
                        + ", pipIndexUrl=" + setOrUnset(pipIndexUrl)
                        + ", pipExtraIndexUrl=" + setOrUnset(pipExtraIndexUrl)
                        + ", pipTrustedHost=" + pipTrustedHost
                        + ", pipCert=" + pipCert
                        + ", pipProxy=" + setOrUnset(pipProxy)
                        + ", wheelhouseDir=" + wheelhouseDir
                        + ", offline=" + offline + "]";
            }

            private static String setOrUnset(String value) {
                return value == null ? "unset" : "set";
            }

            /** Compatibility constructor predating probe/lock/log caps. */
            public Embedded(boolean lazy, String cacheDir,
                            String pythonExecutable, int port,
                            boolean installDependencies,
                            int startupTimeoutSeconds,
                            int healthPollInitialMillis,
                            int healthPollMaxMillis, int restartMaxAttempts,
                            int restartInitialDelaySeconds,
                            int restartMaxDelaySeconds,
                            int shutdownTimeoutSeconds,
                            int maxLogLineLength) {
                this(lazy, cacheDir, pythonExecutable, port,
                        installDependencies, startupTimeoutSeconds,
                        healthPollInitialMillis, healthPollMaxMillis,
                        restartMaxAttempts, restartInitialDelaySeconds,
                        restartMaxDelaySeconds, shutdownTimeoutSeconds,
                        maxLogLineLength, 2, 60, 300, 100,
                        null, null, null, null, null, null, false);
            }

            /** Compatibility constructor predating pip/offline settings. */
            public Embedded(boolean lazy, String cacheDir,
                            String pythonExecutable, int port,
                            boolean installDependencies,
                            int startupTimeoutSeconds,
                            int healthPollInitialMillis,
                            int healthPollMaxMillis, int restartMaxAttempts,
                            int restartInitialDelaySeconds,
                            int restartMaxDelaySeconds,
                            int shutdownTimeoutSeconds,
                            int maxLogLineLength,
                            int healthProbeTimeoutSeconds,
                            int restartStableResetSeconds,
                            int fileLockTimeoutSeconds,
                            int maxLogLinesPerSecond) {
                this(lazy, cacheDir, pythonExecutable, port,
                        installDependencies, startupTimeoutSeconds,
                        healthPollInitialMillis, healthPollMaxMillis,
                        restartMaxAttempts, restartInitialDelaySeconds,
                        restartMaxDelaySeconds, shutdownTimeoutSeconds,
                        maxLogLineLength, healthProbeTimeoutSeconds,
                        restartStableResetSeconds, fileLockTimeoutSeconds,
                        maxLogLinesPerSecond,
                        null, null, null, null, null, null, false);
            }

            public static Embedded defaults() {
                return new Embedded(false, null, null, 0, true, 600, 50,
                        1000, 3, 1, 30, 5, 2000, 2, 60, 300, 100,
                        null, null, null, null, null, null, false);
            }

            private static String blankToNull(String value) {
                return value == null || value.isBlank() ? null : value.trim();
            }
        }

        /**
         * Java-to-AI-service resilience —
         * {@code apiscope.ai-service.resilience.*}: circuit breaker,
         * idempotent-only retries with jitter, and a bulkhead semaphore
         * so AI proxying cannot starve host request threads unboundedly.
         */
        public record Resilience(
                @DefaultValue("true") boolean circuitBreakerEnabled,
                @DefaultValue("5") @Min(1) @Max(10000) int circuitBreakerFailureThreshold,
                @DefaultValue("30") @Min(1) @Max(86400) int circuitBreakerOpenSeconds,
                @DefaultValue("2") @Min(0) @Max(10) int retryMaxAttempts,
                @DefaultValue("200") @Min(0) @Max(60000) int retryInitialDelayMillis,
                @DefaultValue("2000") @Min(0) @Max(300000) int retryMaxDelayMillis,
                @DefaultValue("32") @Min(1) @Max(10000) int maxConcurrentCalls,
                @DefaultValue("5") @Min(0) @Max(3600) int bulkheadWaitSeconds
        ) {
            @ConstructorBinding
            public Resilience {
                if (circuitBreakerFailureThreshold <= 0) {
                    circuitBreakerFailureThreshold = 5;
                }
                if (circuitBreakerOpenSeconds <= 0) circuitBreakerOpenSeconds = 30;
                if (retryMaxAttempts < 0) retryMaxAttempts = 0;
                if (retryInitialDelayMillis < 0) retryInitialDelayMillis = 200;
                if (retryMaxDelayMillis < 0) retryMaxDelayMillis = 2000;
                if (retryMaxDelayMillis < retryInitialDelayMillis) {
                    retryMaxDelayMillis = retryInitialDelayMillis;
                }
                if (maxConcurrentCalls <= 0) maxConcurrentCalls = 32;
                if (bulkheadWaitSeconds < 0) bulkheadWaitSeconds = 5;
                // Clamp to the @Max bounds (defence in depth).
                circuitBreakerFailureThreshold =
                        Math.min(circuitBreakerFailureThreshold, 10000);
                circuitBreakerOpenSeconds =
                        Math.min(circuitBreakerOpenSeconds, 86400);
                retryMaxAttempts = Math.min(retryMaxAttempts, 10);
                retryInitialDelayMillis =
                        Math.min(retryInitialDelayMillis, 60000);
                retryMaxDelayMillis = Math.min(retryMaxDelayMillis, 300000);
                maxConcurrentCalls = Math.min(maxConcurrentCalls, 10000);
                bulkheadWaitSeconds = Math.min(bulkheadWaitSeconds, 3600);
            }

            public static Resilience defaults() {
                return new Resilience(true, 5, 30, 2, 200, 2000, 32, 5);
            }
        }
    }

    /** Peer endpoint aggregation settings — maps to {@code apiscope.index.*}. */
    public record Index(
            @DefaultValue("300") @Min(0) @Max(86400) int peerRefreshSeconds,
            @DefaultValue("5") @Min(1) @Max(60) int peerTimeoutSeconds,
            @DefaultValue("1024") @Min(16) @Max(16384) int peerMaxResponseKb,
            @DefaultValue("0") @Min(0) @Max(3600) int peerFetchDeadlineSeconds
    ) {
        @ConstructorBinding
        public Index {
            if (peerRefreshSeconds < 0) peerRefreshSeconds = 0;
            if (peerTimeoutSeconds <= 0) peerTimeoutSeconds = 5;
            if (peerMaxResponseKb <= 0) peerMaxResponseKb = 1024;
            if (peerFetchDeadlineSeconds < 0) peerFetchDeadlineSeconds = 0;
            // Clamp to the @Max bounds (defence in depth);
            // peerMaxResponseKb is multiplied by 1024 into an int.
            peerRefreshSeconds = Math.min(peerRefreshSeconds, 86400);
            peerTimeoutSeconds = Math.min(peerTimeoutSeconds, 60);
            peerMaxResponseKb = Math.min(peerMaxResponseKb, 16384);
            peerFetchDeadlineSeconds =
                    Math.min(peerFetchDeadlineSeconds, 3600);
        }

        /** Compatibility constructor predating the overall fetch deadline. */
        public Index(int peerRefreshSeconds, int peerTimeoutSeconds,
                     int peerMaxResponseKb) {
            this(peerRefreshSeconds, peerTimeoutSeconds, peerMaxResponseKb, 0);
        }

        public static Index defaults() { return new Index(300, 5, 1024, 0); }

        /** Overall deadline for one parallel peer refresh round. */
        public int effectivePeerFetchDeadlineSeconds() {
            return peerFetchDeadlineSeconds > 0
                    ? peerFetchDeadlineSeconds : peerTimeoutSeconds;
        }
    }

    /**
     * Protection settings — maps to {@code apiscope.security.*}.
     * {@code allowRemoteAdmin} is the explicit opt-out that lets remote,
     * unauthenticated callers trigger reindex/mock-data generation. Execute
     * endpoints keep their separate {@code apiscope.flow.allow-remote-access}
     * opt-out. Neither opt-out is implied by the other.
     */
    public record Security(
            @DefaultValue("false") boolean allowRemoteAdmin,
            @DefaultValue("4096") @Min(1) @Max(1048576) int maxRequestBodyKb
    ) {
        @ConstructorBinding
        public Security {
            if (maxRequestBodyKb <= 0) maxRequestBodyKb = 4096;
            // Clamp to the @Max bound: multiplied by 1024 into an
            // int byte cap, so huge values must not overflow it.
            maxRequestBodyKb = Math.min(maxRequestBodyKb, 1048576);
        }

        /** Compatibility constructor predating the request-body cap. */
        public Security(boolean allowRemoteAdmin) {
            this(allowRemoteAdmin, 4096);
        }

        public static Security defaults() { return new Security(false, 4096); }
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
            @DefaultValue("true") boolean recordAllRequests,
            @DefaultValue("128") @Min(1) @Max(100000) int trafficMaxSamplesPerBucket,
            @DefaultValue("25000") @Min(100) @Max(10000000) int trafficMaxTotalBuckets,
            @DefaultValue("250000") @Min(100) @Max(100000000) int trafficMaxTotalSamples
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
                                    .map(option -> Math.min(option, 10080))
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
            if (trafficMaxSamplesPerBucket <= 0) {
                trafficMaxSamplesPerBucket = 128;
            }
            if (trafficMaxTotalBuckets <= 0) trafficMaxTotalBuckets = 25000;
            if (trafficMaxTotalSamples <= 0) trafficMaxTotalSamples = 250000;
            // Clamp to the @Max bounds (defence in depth).
            topologyWindowMinutes = Math.min(topologyWindowMinutes, 10080);
            refreshSeconds = Math.min(refreshSeconds, 300);
            maxNodes = Math.min(maxNodes, 5000);
            trafficBucketSeconds = Math.min(trafficBucketSeconds, 3600);
            trafficRetentionBuckets =
                    Math.min(trafficRetentionBuckets, 10000);
            trafficMaxEndpoints = Math.min(trafficMaxEndpoints, 10000);
            maxBeans = Math.min(maxBeans, 5000);
            recentTracesLimit = Math.min(recentTracesLimit, 200);
            trafficMaxSamplesPerBucket =
                    Math.min(trafficMaxSamplesPerBucket, 100000);
            trafficMaxTotalBuckets =
                    Math.min(trafficMaxTotalBuckets, 10000000);
            trafficMaxTotalSamples =
                    Math.min(trafficMaxTotalSamples, 100000000);
        }

        /** Compatibility constructor predating the traffic budgets. */
        public Graph(boolean enabled, int topologyWindowMinutes,
                     List<Integer> topologyWindowOptionsMinutes,
                     int refreshSeconds, int maxNodes,
                     int trafficBucketSeconds, int trafficRetentionBuckets,
                     int trafficMaxEndpoints, int maxBeans,
                     int recentTracesLimit, boolean recordAllRequests) {
            this(enabled, topologyWindowMinutes,
                    topologyWindowOptionsMinutes, refreshSeconds, maxNodes,
                    trafficBucketSeconds, trafficRetentionBuckets,
                    trafficMaxEndpoints, maxBeans, recentTracesLimit,
                    recordAllRequests, 128, 25000, 250000);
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
                    10, 180, 500, 300, 20, true, 128, 25000, 250000);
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
            @DefaultValue("2") @Min(1) @Max(30) int peerTimeoutSeconds,
            String peerProxy,
            List<String> peerNoProxy
    ) {
        @ConstructorBinding
        public Tracing {
            peers = peers == null ? List.of() : List.copyOf(peers);
            peerProxy = validProxyUrl(peerProxy);
            peerNoProxy = peerNoProxy == null ? List.of()
                    : peerNoProxy.stream()
                            .filter(e -> e != null && !e.isBlank())
                            .map(String::trim).toList();
            if (!(samplingRatio >= 0.0 && samplingRatio <= 1.0)) {
                throw new IllegalArgumentException(
                        "apiscope.tracing.sampling-ratio must be between 0 and 1");
            }
            // Clamp to the @Max bounds (defence in depth).
            maxSpans = Math.min(maxSpans, 1000000);
            peerTimeoutSeconds = Math.min(peerTimeoutSeconds, 30);
        }

        /** Compatibility constructor predating peer proxy settings. */
        public Tracing(boolean enabled, String serviceName,
                       List<String> peers, String peerToken,
                       double samplingRatio, int maxSpans,
                       int peerTimeoutSeconds) {
            this(enabled, serviceName, peers, peerToken, samplingRatio,
                    maxSpans, peerTimeoutSeconds, null, List.of());
        }

        public static Tracing defaults() {
            return new Tracing(false, null, List.of(), null, 1.0, 10000, 2,
                    null, List.of());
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
            List<String>            trustedProxies,
            @DefaultValue("10000")  @Min(10) @Max(1000000) int maxBuckets
    ) {
        @ConstructorBinding
        public RateLimit {
            trustedProxies = trustedProxies == null ? List.of() : List.copyOf(trustedProxies);
            if (maxBuckets <= 0) maxBuckets = 10000;
            // Clamp to the @Max bounds (defence in depth).
            requestsPerMinute = Math.min(requestsPerMinute, 10000);
            maxBuckets = Math.min(maxBuckets, 1000000);
        }

        /** Compatibility constructor predating {@code max-buckets}. */
        public RateLimit(boolean enabled, int requestsPerMinute,
                         List<String> trustedProxies) {
            this(enabled, requestsPerMinute, trustedProxies, 10000);
        }
    }
}
