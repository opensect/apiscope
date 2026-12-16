package com.apiscope.core.graph;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.scanner.ApiEndpointMetadata;

import java.util.List;

/** Shared property/endpoint builders for graph tests. */
final class GraphTestSupport {

    private GraphTestSupport() {}

    static ApiScopeProperties props(ApiScopeProperties.Graph graph) {
        return new ApiScopeProperties(
                true, 5, null, "./apiscope-vector-store.json",
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of()), null,
                null, null, null, List.of(), null, null, null, graph);
    }

    static ApiScopeProperties props() {
        return props(ApiScopeProperties.Graph.defaults());
    }

    static ApiScopeProperties.Graph graph(int maxNodes, int maxBeans) {
        return new ApiScopeProperties.Graph(true, 60, List.of(5, 15, 60, 360),
                5, maxNodes, 10, 180, 500, maxBeans, 20);
    }

    static ApiEndpointMetadata endpoint(String service, String method, String path,
                                        String controller, String controllerPackage) {
        return new ApiEndpointMetadata(path, method, controller, controllerPackage,
                "handler", "", List.of(), List.of(), List.of(), null, List.of(),
                "Object", false, false, service, List.of(), List.of(),
                List.of(), List.of(), List.of());
    }
}
