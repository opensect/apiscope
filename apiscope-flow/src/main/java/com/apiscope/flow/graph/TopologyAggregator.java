package com.apiscope.flow.graph;

import com.apiscope.flow.tracing.Span;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure aggregation of retained spans into the service topology the Graph
 * view renders. No I/O and no clock access — callers pass the span
 * snapshot, settings, configured peer labels, the local service name,
 * and "now", which keeps every rule unit-testable.
 *
 * <p>Node rules: the local service is always present; services come from
 * server spans; client-span targets become nodes keyed by the
 * {@code peer.service} attribute when present (a configured peer,
 * {@code kind=service}) and otherwise by {@code server.address[:port]}
 * ({@code kind=external}); database spans become
 * {@code db:<db.system>[.<db.name>]} nodes labelled
 * {@code "<system> database"}. Configured peers with no traffic in the
 * window still appear with {@code state=configured}. Node stats come
 * from server spans (services), client spans (targets), or db spans
 * (databases); edges run from the calling span's service to the target
 * node. Internal spans never create nodes or edges.</p>
 *
 * <p>Only spans starting inside the window count toward stats; trace
 * summaries describe the whole retained trace. Percentiles are
 * nearest-rank. The node cap keeps the local service plus the busiest
 * nodes and reports {@code truncated} instead of failing.</p>
 */
public class TopologyAggregator {

    /** Safety bound on the per-node/per-edge operation breakdown. */
    static final int MAX_OPERATIONS = 20;

    public TopologyResponse topology(List<Span> spans, GraphSettings settings,
                                     List<String> configuredPeerLabels,
                                     String localService, int windowMinutes,
                                     long nowEpochMs) {
        Model model = build(spans, settings, configuredPeerLabels,
                localService, windowMinutes, nowEpochMs);
        List<NodeAcc> kept = capNodes(model, settings.maxNodes());
        Set<String> keptIds = new LinkedHashSet<>();
        kept.forEach(node -> keptIds.add(node.id));
        boolean truncated = kept.size() < model.nodes.size();

        List<GraphNode> nodes = kept.stream()
                .sorted(nodeOrder(model.localService))
                .map(NodeAcc::toNode)
                .toList();
        List<GraphEdge> edges = model.edges.values().stream()
                .filter(edge -> keptIds.contains(edge.source)
                        && keptIds.contains(edge.target))
                .sorted(Comparator.comparingLong((EdgeAcc e) -> e.stats.requests)
                        .reversed()
                        .thenComparing(e -> e.source)
                        .thenComparing(e -> e.target))
                .map(EdgeAcc::toEdge)
                .toList();

        List<String> warnings = new ArrayList<>();
        if (model.windowSpanCount == 0) {
            warnings.add("No spans were recorded in the last " + windowMinutes
                    + " minutes. Make some requests to this service, then refresh.");
        }
        if (truncated) {
            warnings.add("Showing the " + kept.size() + " busiest of "
                    + model.nodes.size() + " nodes. Raise apiscope.graph.max-nodes "
                    + "or pick a shorter window to see the rest.");
        }
        return new TopologyResponse(nowEpochMs, windowMinutes,
                settings.topologyWindowOptionsMinutes(), settings.refreshSeconds(),
                model.localService, nodes, edges, truncated, warnings);
    }

    public NodeDetailResponse nodeDetail(List<Span> spans, GraphSettings settings,
                                         List<String> configuredPeerLabels,
                                         String localService, String service,
                                         int windowMinutes, long nowEpochMs) {
        Model model = build(spans, settings, configuredPeerLabels,
                localService, windowMinutes, nowEpochMs);
        NodeAcc node = model.nodes.get(service);
        List<TraceSummary> traces = recentTraces(spans, model,
                span -> service.equals(span.serviceName())
                        || service.equals(targetNodeId(span)),
                span -> "server".equals(span.kind())
                        && service.equals(span.serviceName()),
                settings.recentTracesLimit());
        if (node == null) {
            return new NodeDetailResponse(service, service, "service", "idle",
                    windowMinutes, 0, 0, 0.0, 0.0, 0, List.of(), traces);
        }
        Stats stats = node.stats;
        return new NodeDetailResponse(service, node.label, node.kind, node.state(),
                windowMinutes, stats.requests, stats.errors, stats.errorRate(),
                stats.avgMs(), stats.p95Ms(), stats.operations(), traces);
    }

    public EdgeTracesResponse edgeTraces(List<Span> spans, GraphSettings settings,
                                         String localService, String source,
                                         String target, int windowMinutes,
                                         long nowEpochMs) {
        Model model = build(spans, settings, List.of(),
                localService, windowMinutes, nowEpochMs);
        List<TraceSummary> traces = recentTraces(spans, model,
                span -> isCallSpan(span)
                        && source.equals(serviceOf(span, model.localService))
                        && target.equals(targetNodeId(span)),
                span -> true,
                settings.recentTracesLimit());
        return new EdgeTracesResponse(source, target, windowMinutes, traces);
    }

    // ── Model building ───────────────────────────────────────────────────

    private Model build(List<Span> spans, GraphSettings settings,
                        List<String> configuredPeerLabels, String localService,
                        int windowMinutes, long nowEpochMs) {
        String local = localService == null || localService.isBlank()
                ? "unknown-service" : localService.trim();
        Model model = new Model(local);
        model.node(local, local, "service");
        if (configuredPeerLabels != null) {
            for (String label : configuredPeerLabels) {
                if (label != null && !label.isBlank()) {
                    model.node(label.trim(), label.trim(), "service").configured = true;
                }
            }
        }
        long cutoff = nowEpochMs - windowMinutes * 60_000L;
        model.cutoff = cutoff;
        model.nowEpochMs = nowEpochMs;
        if (spans == null) return model;
        for (Span span : spans) {
            if (span == null || span.startEpochMs() < cutoff
                    || span.startEpochMs() > nowEpochMs) {
                continue;
            }
            model.windowSpanCount++;
            switch (span.kind() == null ? "" : span.kind()) {
                case "server" -> {
                    String service = serviceOf(span, local);
                    model.node(service, service, "service").stats.add(span);
                }
                case "client", "db" -> addCall(model, span);
                default -> {
                    // Internal spans enrich traces, not the topology.
                }
            }
        }
        return model;
    }

    private void addCall(Model model, Span span) {
        String targetId = targetNodeId(span);
        if (targetId == null) return;
        boolean db = "db".equals(span.kind());
        NodeAcc target = db
                ? model.node(targetId, dbLabel(span), "database")
                : model.node(targetId, targetId,
                        peerService(span) != null ? "service" : "external");
        String source = serviceOf(span, model.localService);
        // Self-call: the target node is the calling service itself,
        // whose stats already come from its server spans — adding the
        // client span too would double-count every request. The edge
        // still records the call.
        if (!source.equals(targetId)) {
            target.stats.add(span);
        }
        // The source service may have no server spans of its own in the
        // window; it still needs a node or the edge would dangle. Its
        // stats (including last-seen) stay server-span based.
        model.node(source, source, "service");
        model.edge(source, targetId, db ? "db" : "http").stats.add(span);
    }

    private List<NodeAcc> capNodes(Model model, int maxNodes) {
        List<NodeAcc> all = new ArrayList<>(model.nodes.values());
        if (all.size() <= maxNodes) return all;
        all.sort(Comparator
                .comparing((NodeAcc n) -> !n.id.equals(model.localService))
                .thenComparing(Comparator.comparingLong(
                        (NodeAcc n) -> n.stats.requests).reversed())
                .thenComparing(Comparator.comparingLong(
                        (NodeAcc n) -> n.stats.lastSeenOrZero()).reversed())
                .thenComparing(n -> n.id));
        return new ArrayList<>(all.subList(0, maxNodes));
    }

    private Comparator<NodeAcc> nodeOrder(String localService) {
        return Comparator
                .comparing((NodeAcc n) -> !n.id.equals(localService))
                .thenComparing(Comparator.comparingLong(
                        (NodeAcc n) -> n.stats.requests).reversed())
                .thenComparing(n -> n.id);
    }

    // ── Recent traces ────────────────────────────────────────────────────

    private interface SpanPredicate {
        boolean test(Span span);
    }

    /**
     * Newest traces containing a relevant span that starts inside the
     * window. The representative operation prefers {@code preferred}
     * spans (e.g. the node's own server span), else the earliest
     * relevant span.
     */
    private List<TraceSummary> recentTraces(List<Span> spans, Model model,
                                            SpanPredicate relevant,
                                            SpanPredicate preferred,
                                            int limit) {
        if (spans == null || spans.isEmpty()) return List.of();
        Map<String, List<Span>> byTrace = new LinkedHashMap<>();
        for (Span span : spans) {
            if (span != null && span.traceId() != null) {
                byTrace.computeIfAbsent(span.traceId(), id -> new ArrayList<>())
                        .add(span);
            }
        }
        List<TraceSummary> summaries = new ArrayList<>();
        for (Map.Entry<String, List<Span>> entry : byTrace.entrySet()) {
            List<Span> trace = entry.getValue();
            List<Span> relevantInWindow = trace.stream()
                    .filter(span -> span.startEpochMs() >= model.cutoff
                            && span.startEpochMs() <= model.nowEpochMs)
                    .filter(relevant::test)
                    .toList();
            if (relevantInWindow.isEmpty()) continue;
            Span representative = relevantInWindow.stream()
                    .filter(preferred::test)
                    .min(Comparator.comparingLong(Span::startEpochMs))
                    .orElseGet(() -> relevantInWindow.stream()
                            .min(Comparator.comparingLong(Span::startEpochMs))
                            .orElseThrow());
            long start = trace.stream().mapToLong(Span::startEpochMs).min().orElse(0);
            long end = trace.stream().mapToLong(Span::endEpochMs).max().orElse(start);
            boolean error = trace.stream().anyMatch(TopologyAggregator::isError);
            summaries.add(new TraceSummary(entry.getKey(),
                    representative.operationName(), start,
                    Math.max(0, end - start), error ? "error" : "ok", trace.size()));
        }
        summaries.sort(Comparator.comparingLong(TraceSummary::startEpochMs)
                .reversed().thenComparing(TraceSummary::traceId));
        return summaries.size() <= limit
                ? List.copyOf(summaries)
                : List.copyOf(summaries.subList(0, limit));
    }

    // ── Span attribute helpers ───────────────────────────────────────────

    private static boolean isError(Span span) {
        return "error".equals(span.status());
    }

    private static boolean isCallSpan(Span span) {
        return "client".equals(span.kind()) || "db".equals(span.kind());
    }

    private static String serviceOf(Span span, String fallback) {
        String service = span.serviceName();
        return service == null || service.isBlank() ? fallback : service.trim();
    }

    /** Node id a client/db span points at, or null when unknowable. */
    static String targetNodeId(Span span) {
        if (span == null) return null;
        if ("db".equals(span.kind())) {
            String system = attribute(span, "db.system");
            // Local spans never set db.name; peer spans from other
            // APIScope versions may, and then it distinguishes databases.
            String name = attribute(span, "db.name");
            String id = "db:" + (system == null ? "unknown" : system);
            return name == null ? id : id + "." + name;
        }
        if (!"client".equals(span.kind())) return null;
        String peer = peerService(span);
        if (peer != null) return peer;
        String address = attribute(span, "server.address");
        if (address == null) return null;
        Object port = span.attributes().get("server.port");
        return port instanceof Number number && number.intValue() > 0
                ? address + ":" + number.intValue() : address;
    }

    private static String peerService(Span span) {
        return attribute(span, "peer.service");
    }

    private static String dbLabel(Span span) {
        String system = attribute(span, "db.system");
        return (system == null ? "unknown" : system) + " database";
    }

    private static String attribute(Span span, String key) {
        Object value = span.attributes() == null ? null : span.attributes().get(key);
        if (value == null) return null;
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    // ── Accumulators ─────────────────────────────────────────────────────

    private static final class Model {
        final String localService;
        final Map<String, NodeAcc> nodes = new LinkedHashMap<>();
        final Map<String, EdgeAcc> edges = new LinkedHashMap<>();
        long windowSpanCount;
        long cutoff;
        long nowEpochMs;

        Model(String localService) {
            this.localService = localService;
        }

        NodeAcc node(String id, String label, String kind) {
            return nodes.computeIfAbsent(id, key -> new NodeAcc(key, label, kind));
        }

        EdgeAcc edge(String source, String target, String kind) {
            return edges.computeIfAbsent(source + "\n" + target + "\n" + kind,
                    key -> new EdgeAcc(source, target, kind));
        }
    }

    private static final class NodeAcc {
        final String id;
        final String label;
        final String kind;
        final Stats stats = new Stats();
        boolean configured;

        NodeAcc(String id, String label, String kind) {
            this.id = id;
            this.label = label;
            this.kind = kind;
        }

        String state() {
            if (stats.requests > 0) return "active";
            return configured ? "configured" : "idle";
        }

        GraphNode toNode() {
            return new GraphNode(id, label, kind, state(), stats.requests,
                    stats.errors, stats.errorRate(), stats.avgMs(), stats.p95Ms(),
                    stats.lastSeenEpochMs);
        }
    }

    private static final class EdgeAcc {
        final String source;
        final String target;
        final String kind;
        final Stats stats = new Stats();

        EdgeAcc(String source, String target, String kind) {
            this.source = source;
            this.target = target;
            this.kind = kind;
        }

        GraphEdge toEdge() {
            // Kind is part of the id: http and db edges between the
            // same pair are distinct edges and must not collide.
            return new GraphEdge(source + "->" + target + ":" + kind,
                    source, target, kind,
                    stats.requests, stats.errors, stats.errorRate(), stats.avgMs(),
                    stats.p95Ms(), stats.lastSeenEpochMs, stats.operations());
        }
    }

    private static final class Stats {
        long requests;
        long errors;
        Long lastSeenEpochMs;
        final List<Long> durationsMs = new ArrayList<>();
        final Map<String, Stats> byOperation = new LinkedHashMap<>();

        void add(Span span) {
            requests++;
            if (isError(span)) errors++;
            durationsMs.add(Math.max(0, span.durationMs()));
            touch(span);
            String operation = span.operationName() == null
                    || span.operationName().isBlank()
                    ? "unknown operation" : span.operationName();
            byOperation.computeIfAbsent(operation, key -> new Stats()).addLeaf(span);
        }

        private void addLeaf(Span span) {
            requests++;
            if (isError(span)) errors++;
            durationsMs.add(Math.max(0, span.durationMs()));
            touch(span);
        }

        void touch(Span span) {
            if (lastSeenEpochMs == null || span.startEpochMs() > lastSeenEpochMs) {
                lastSeenEpochMs = span.startEpochMs();
            }
        }

        long lastSeenOrZero() {
            return lastSeenEpochMs == null ? 0 : lastSeenEpochMs;
        }

        double errorRate() {
            return requests == 0 ? 0.0 : (double) errors / requests;
        }

        double avgMs() {
            if (durationsMs.isEmpty()) return 0.0;
            long total = 0;
            for (long duration : durationsMs) total += duration;
            return (double) total / durationsMs.size();
        }

        /** Nearest-rank 95th percentile. */
        long p95Ms() {
            if (durationsMs.isEmpty()) return 0;
            List<Long> sorted = new ArrayList<>(durationsMs);
            sorted.sort(Long::compareTo);
            int rank = (int) Math.ceil(0.95 * sorted.size());
            return sorted.get(Math.max(0, rank - 1));
        }

        List<OperationStats> operations() {
            return byOperation.entrySet().stream()
                    .map(entry -> new OperationStats(entry.getKey(),
                            entry.getValue().requests, entry.getValue().errors,
                            entry.getValue().avgMs(), entry.getValue().p95Ms()))
                    .sorted(Comparator.comparingLong(OperationStats::requests)
                            .reversed().thenComparing(OperationStats::operationName))
                    .limit(MAX_OPERATIONS)
                    .toList();
        }
    }
}
