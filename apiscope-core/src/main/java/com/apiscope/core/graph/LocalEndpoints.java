package com.apiscope.core.graph;

import com.apiscope.core.peers.ServiceNames;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.apiscope.core.scanner.EndpointRepository;
import org.springframework.core.env.Environment;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The local service's endpoints, grouped by controller, for linking
 * controller beans (and, through repositories, database tables) to the
 * endpoints they serve.
 *
 * <p>The {@link EndpointRepository} may include aggregated peer
 * endpoints; those belong to other services and must not be attached to
 * local beans. An endpoint is local when its service name is blank
 * (APIScope's convention for "this app") or matches
 * {@code spring.application.name}.</p>
 */
final class LocalEndpoints {

    private LocalEndpoints() {}

    /** Key: {@code packageName#ControllerSimpleName}. Never throws. */
    static Map<String, List<BeanGraphResponse.EndpointRef>> byController(
            EndpointRepository repository, Environment environment,
            List<String> warnings) {
        Map<String, List<BeanGraphResponse.EndpointRef>> grouped = new LinkedHashMap<>();
        try {
            String localService = environment == null
                    ? null : environment.getProperty("spring.application.name");
            List<ApiEndpointMetadata> endpoints = repository == null
                    ? List.of() : repository.getScannedEndpoints();
            if (endpoints == null) return grouped;
            for (ApiEndpointMetadata endpoint : endpoints) {
                if (endpoint == null || !isLocal(endpoint.serviceName(), localService)) {
                    continue;
                }
                String key = key(endpoint.controllerPackage(), endpoint.controllerName());
                grouped.computeIfAbsent(key, ignored -> new ArrayList<>())
                        .add(new BeanGraphResponse.EndpointRef(
                                endpoint.httpMethod(), endpoint.path()));
            }
        } catch (Throwable ex) {
            warnings.add("Endpoints could not be linked to controller beans ("
                    + ex.getClass().getSimpleName()
                    + "); the bean graph is shown without endpoint lists.");
        }
        return grouped;
    }

    static boolean isLocal(String endpointService, String localService) {
        if (endpointService == null || endpointService.isBlank()) return true;
        return ServiceNames.same(endpointService, localService);
    }

    static String key(String packageName, String controllerName) {
        return (packageName == null ? "" : packageName) + "#"
                + (controllerName == null ? "" : controllerName);
    }

    /**
     * Endpoints for one controller type. Matches on package + simple
     * name; endpoints scanned without a package match on name alone.
     */
    static List<BeanGraphResponse.EndpointRef> forController(
            Map<String, List<BeanGraphResponse.EndpointRef>> grouped, Class<?> type) {
        List<BeanGraphResponse.EndpointRef> exact =
                grouped.get(key(type.getPackageName(), type.getSimpleName()));
        if (exact != null) return exact;
        List<BeanGraphResponse.EndpointRef> nameOnly =
                grouped.get(key(null, type.getSimpleName()));
        return nameOnly == null ? List.of() : nameOnly;
    }
}
