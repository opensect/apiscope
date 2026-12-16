package com.apiscope.flow.graph;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;

import java.util.List;

/**
 * Interactive-graph settings, mirroring {@code apiscope.graph.*} as bound
 * by the core module. Flow has no core dependency, so the values are read
 * from the {@link Environment} with Boot's {@link Binder} (the same
 * approach as the shared peer configuration). Defaults and clamps match
 * core's {@code ApiScopeProperties.Graph}; a malformed value is ignored
 * with a warning and the default applies — graph configuration must never
 * stop the host app from starting.
 *
 * @param enabled                     master switch for the graph endpoints
 * @param topologyWindowMinutes       default topology/traffic window
 * @param topologyWindowOptionsMinutes window choices offered to the UI
 * @param refreshSeconds              UI live-refresh interval hint
 * @param maxNodes                    topology node cap (truncation flag
 *                                    is set instead of failing)
 * @param recentTracesLimit           traces returned per node/edge lookup
 * @param recordAllRequests           record server spans for ordinary
 *                                    traffic too (not only requests
 *                                    carrying trace headers), so the
 *                                    topology graph has data; sampling
 *                                    still applies
 */
public record GraphSettings(
        boolean enabled,
        int topologyWindowMinutes,
        List<Integer> topologyWindowOptionsMinutes,
        int refreshSeconds,
        int maxNodes,
        int recentTracesLimit,
        boolean recordAllRequests
) {

    private static final Logger log = LoggerFactory.getLogger(GraphSettings.class);

    /** Largest window any graph endpoint accepts (one week). */
    public static final int MAX_WINDOW_MINUTES = 10080;

    public GraphSettings {
        topologyWindowMinutes = normalize(topologyWindowMinutes, 60, 1, MAX_WINDOW_MINUTES);
        topologyWindowOptionsMinutes = normalizeOptions(topologyWindowOptionsMinutes);
        refreshSeconds = normalize(refreshSeconds, 5, 1, 300);
        maxNodes = normalize(maxNodes, 200, 10, 5000);
        recentTracesLimit = normalize(recentTracesLimit, 20, 1, 200);
    }

    /** Compatibility constructor predating {@code record-all-requests}. */
    public GraphSettings(boolean enabled, int topologyWindowMinutes,
                         List<Integer> topologyWindowOptionsMinutes,
                         int refreshSeconds, int maxNodes, int recentTracesLimit) {
        this(enabled, topologyWindowMinutes, topologyWindowOptionsMinutes,
                refreshSeconds, maxNodes, recentTracesLimit, true);
    }

    public static GraphSettings defaults() {
        return new GraphSettings(true, 60, List.of(5, 15, 60, 360), 5, 200, 20, true);
    }

    public static GraphSettings fromEnvironment(Environment environment) {
        if (environment == null) return defaults();
        Binder binder = Binder.get(environment);
        return new GraphSettings(
                bind(binder, "apiscope.graph.enabled", Boolean.class, true),
                bind(binder, "apiscope.graph.topology-window-minutes", Integer.class, 60),
                bindOptions(binder),
                bind(binder, "apiscope.graph.refresh-seconds", Integer.class, 5),
                bind(binder, "apiscope.graph.max-nodes", Integer.class, 200),
                bind(binder, "apiscope.graph.recent-traces-limit", Integer.class, 20),
                bind(binder, "apiscope.graph.record-all-requests", Boolean.class, true));
    }

    /** Clamps a requested window into [1, {@value #MAX_WINDOW_MINUTES}]. */
    public int clampWindowMinutes(Integer requested) {
        if (requested == null) return topologyWindowMinutes;
        return Math.max(1, Math.min(MAX_WINDOW_MINUTES, requested));
    }

    private static <T> T bind(Binder binder, String name, Class<T> type, T fallback) {
        try {
            T value = binder.bind(name, Bindable.of(type)).orElse(null);
            return value == null ? fallback : value;
        } catch (RuntimeException ex) {
            log.warn("Ignoring invalid {} setting; using the default instead", name);
            return fallback;
        }
    }

    private static List<Integer> bindOptions(Binder binder) {
        try {
            return binder.bind("apiscope.graph.topology-window-options-minutes",
                    Bindable.listOf(Integer.class)).orElse(null);
        } catch (RuntimeException ex) {
            log.warn("Ignoring invalid apiscope.graph.topology-window-options-minutes "
                    + "setting; using the defaults instead");
            return null;
        }
    }

    /** Zero/negative means "unset" and takes the default; the rest clamps. */
    private static int normalize(int value, int fallback, int min, int max) {
        if (value <= 0) return fallback;
        return Math.max(min, Math.min(max, value));
    }

    private static List<Integer> normalizeOptions(List<Integer> options) {
        if (options == null || options.isEmpty()) return List.of(5, 15, 60, 360);
        List<Integer> cleaned = options.stream()
                .filter(option -> option != null && option > 0)
                .map(option -> Math.min(MAX_WINDOW_MINUTES, option))
                .distinct().sorted().toList();
        return cleaned.isEmpty() ? List.of(60) : cleaned;
    }
}
