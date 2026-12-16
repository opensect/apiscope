package com.apiscope.core.graph;

import java.util.List;

/**
 * Bean dependency graph returned by {@code GET /apiscope/api/graph/beans}.
 *
 * <p>Only application beans are included: framework/infrastructure beans
 * (Spring, Hibernate, Jackson, Micrometer, Apache, JDK, APIScope itself)
 * are filtered out. {@code layer} is one of {@code controller},
 * {@code service}, {@code repository}, {@code component} or {@code other}.
 * Edge {@code kind} is {@code bean-reference} when the dependency comes
 * from the bean definition itself (constructor/property reference) and
 * {@code type-match} when it was inferred from a constructor parameter,
 * {@code @Autowired}/{@code @Inject} field or setter type. Controller
 * nodes carry the local endpoints they serve. When the
 * {@code apiscope.graph.max-beans} cap cuts the graph, {@code truncated}
 * is true and {@code warnings} explains it in plain English; individual
 * beans that could not be inspected are skipped with a warning instead
 * of failing the whole graph.</p>
 */
public record BeanGraphResponse(
        long generatedAtEpochMs,
        List<Node> nodes,
        List<Edge> edges,
        boolean truncated,
        List<String> warnings
) {
    public BeanGraphResponse {
        nodes = nodes == null ? List.of() : List.copyOf(nodes);
        edges = edges == null ? List.of() : List.copyOf(edges);
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }

    /** One application bean. {@code id} is the Spring bean name. */
    public record Node(
            String id,
            String label,
            String className,
            String packageName,
            String layer,
            List<EndpointRef> endpoints
    ) {
        public Node {
            endpoints = endpoints == null ? List.of() : List.copyOf(endpoints);
        }
    }

    /** An endpoint served by a controller bean (local service only). */
    public record EndpointRef(String method, String path) {}

    /** {@code source} depends on {@code target}. */
    public record Edge(String source, String target, String kind) {}
}
