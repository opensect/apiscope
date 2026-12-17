package com.apiscope.autoconfigure;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Deprecated alias for the pre-rename {@code agentic.docs.*} property
 * prefix: every {@code agentic.docs.X} value is exposed as
 * {@code apiscope.X} at the lowest precedence, so existing user
 * configuration keeps working and {@code apiscope.*} always wins when
 * both are set in files. Logs one deprecation warning when the alias
 * is used.
 *
 * <p>Environment-variable style is honoured too for the known
 * properties: {@code AGENTIC_DOCS_ENABLED},
 * {@code AGENTIC_DOCS_FLOW_ALLOW_REMOTE_ACCESS} (and Spring's relaxed
 * {@code AGENTIC_DOCS_FLOW_ALLOWREMOTEACCESS} spelling) map to their
 * {@code apiscope.*} equivalents. Env-derived aliases sit just below
 * the real system-environment source, so an explicit
 * {@code APISCOPE_*} variable still wins, while a legacy env var
 * keeps normal environment precedence over config files.</p>
 *
 * <p>Registered via {@code META-INF/spring.factories}. Runs just after
 * config data is loaded (so {@code application.properties} values are
 * visible) but before other post-processors that may consume
 * properties — not at lowest precedence.</p>
 */
public class DeprecatedPropertyAliasEnvironmentPostProcessor
        implements EnvironmentPostProcessor, Ordered {

    private static final Logger log = LoggerFactory.getLogger(
            DeprecatedPropertyAliasEnvironmentPostProcessor.class);

    static final String LEGACY_PREFIX = "agentic.docs.";
    static final String CURRENT_PREFIX = "apiscope.";
    static final String SOURCE_NAME = "apiscopeDeprecatedAgenticDocsAlias";
    static final String ENV_SOURCE_NAME = "apiscopeDeprecatedAgenticDocsEnvAlias";
    private static final String SYSTEM_ENVIRONMENT_SOURCE = "systemEnvironment";

    /** Known apiscope.* suffixes, for env-var-style alias probing. */
    static final List<String> KNOWN_SUFFIXES = List.of(
            "enabled", "top-k", "system-prompt", "vector-store-path",
            "admin-token", "peers", "peer-token",
            "rate-limit.enabled", "rate-limit.requests-per-minute",
            "rate-limit.trusted-proxies", "cors.allowed-origins",
            "llm.provider", "llm.embedding-provider", "llm.api-key",
            "llm.embedding-api-key", "llm.chat-model", "llm.embedding-model",
            "llm.base-url", "llm.embedding-base-url",
            "llm.models-timeout-seconds", "llm.models-page-size",
            "llm.timeout-seconds",
            "flow.enabled", "flow.allow-remote-access",
            "flow.connect-timeout-seconds", "flow.read-timeout-seconds",
            "testing.connect-timeout-seconds", "testing.read-timeout-seconds",
            "testing.max-request-body-chars", "testing.max-response-kb",
            "tracing.enabled", "tracing.service-name", "tracing.peers",
            "tracing.peer-token", "tracing.sampling-ratio",
            "tracing.max-spans", "tracing.peer-timeout-seconds",
            "index.peer-refresh-seconds", "index.peer-timeout-seconds",
            "index.peer-max-response-kb", "security.allow-remote-admin",
            "graph.enabled", "graph.topology-window-minutes",
            "graph.topology-window-options-minutes", "graph.refresh-seconds",
            "graph.max-nodes", "graph.traffic-bucket-seconds",
            "graph.traffic-retention-buckets", "graph.traffic-max-endpoints",
            "graph.max-beans", "graph.recent-traces-limit",
            "graph.record-all-requests", "retrieval.candidate-pool-size",
            "retrieval.min-score");

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment,
                                       SpringApplication application) {
        Map<String, Object> aliases = new LinkedHashMap<>();
        for (PropertySource<?> source : environment.getPropertySources()) {
            if (source instanceof EnumerablePropertySource<?> enumerable) {
                for (String name : enumerable.getPropertyNames()) {
                    if (name.startsWith(LEGACY_PREFIX)) {
                        String current = CURRENT_PREFIX
                                + name.substring(LEGACY_PREFIX.length());
                        aliases.putIfAbsent(current, enumerable.getProperty(name));
                    }
                }
            }
        }
        Map<String, Object> envAliases = envAliases(environment);
        MutablePropertySources sources = environment.getPropertySources();
        if (!envAliases.isEmpty()) {
            MapPropertySource envSource =
                    new MapPropertySource(ENV_SOURCE_NAME, envAliases);
            if (sources.contains(SYSTEM_ENVIRONMENT_SOURCE)) {
                sources.addAfter(SYSTEM_ENVIRONMENT_SOURCE, envSource);
            } else {
                sources.addFirst(envSource);
            }
        }
        if (!aliases.isEmpty()) {
            sources.addLast(new MapPropertySource(SOURCE_NAME, aliases));
        }
        if (!aliases.isEmpty() || !envAliases.isEmpty()) {
            java.util.Set<String> names = new java.util.TreeSet<>(aliases.keySet());
            names.addAll(envAliases.keySet());
            log.warn("[APIScope] Deprecated agentic.docs.* properties detected ({}); "
                    + "they are honoured as aliases for apiscope.* — please migrate, "
                    + "the alias may be removed in a future major version.", names);
        }
    }

    /**
     * Probe env-var spellings of the known legacy properties. Exact
     * name lookup hits the system-environment source; the canonical
     * legacy name is probed too so relaxed matching also applies.
     */
    private Map<String, Object> envAliases(ConfigurableEnvironment environment) {
        Map<String, Object> envAliases = new LinkedHashMap<>();
        for (String suffix : KNOWN_SUFFIXES) {
            String value = null;
            for (String envName : envNames(suffix)) {
                value = environment.getProperty(envName);
                if (value != null) break;
            }
            if (value == null) {
                // Relaxed lookup: agentic.docs.enabled also matches
                // AGENTIC_DOCS_ENABLED in the system environment.
                value = environment.getProperty(LEGACY_PREFIX + suffix);
                // Only count it as env-derived when it did not come from
                // an enumerable (file) source already handled above.
                if (value != null && fromEnumerableSource(environment,
                        LEGACY_PREFIX + suffix)) {
                    value = null;
                }
            }
            if (value != null) {
                envAliases.put(CURRENT_PREFIX + suffix, value);
            }
        }
        return envAliases;
    }

    private boolean fromEnumerableSource(ConfigurableEnvironment environment,
                                         String name) {
        for (PropertySource<?> source : environment.getPropertySources()) {
            if (source instanceof EnumerablePropertySource<?> enumerable
                    && enumerable.containsProperty(name)) {
                return true;
            }
        }
        return false;
    }

    /** AGENTIC_DOCS_FLOW_ALLOW_REMOTE_ACCESS + relaxed ...ALLOWREMOTEACCESS. */
    static List<String> envNames(String suffix) {
        String upper = suffix.toUpperCase(Locale.ROOT);
        String underscored = "AGENTIC_DOCS_"
                + upper.replace('.', '_').replace('-', '_');
        String relaxed = "AGENTIC_DOCS_"
                + upper.replace('.', '_').replace("-", "");
        return underscored.equals(relaxed)
                ? List.of(underscored) : List.of(underscored, relaxed);
    }

    @Override
    public int getOrder() {
        // Just after ConfigDataEnvironmentPostProcessor
        // (HIGHEST_PRECEDENCE + 10), so config files are loaded but
        // later post-processors already see the aliases.
        return Ordered.HIGHEST_PRECEDENCE + 100;
    }
}
