package com.apiscope.core.peers;

import com.apiscope.core.scanner.ApiEndpointMetadata;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Merges local and peer endpoints into one list, local first. Only exact
 * duplicates (same normalised service, method, path and handler) collapse
 * — for example a peer re-exporting this service's own endpoints back to
 * it. The same method+path from two different services is always kept
 * twice, once per service.
 */
final class EndpointMerger {

    private EndpointMerger() {}

    static List<ApiEndpointMetadata> merge(List<ApiEndpointMetadata> local,
                                           List<ApiEndpointMetadata> peers) {
        Map<String, ApiEndpointMetadata> byIdentity = new LinkedHashMap<>();
        List<ApiEndpointMetadata> all = new ArrayList<>(local.size() + peers.size());
        all.addAll(local);
        all.addAll(peers);
        for (ApiEndpointMetadata endpoint : all) {
            byIdentity.putIfAbsent(identity(endpoint), endpoint);
        }
        return List.copyOf(byIdentity.values());
    }

    private static String identity(ApiEndpointMetadata endpoint) {
        return ServiceNames.normalized(endpoint.serviceName())
                + "|" + (endpoint.httpMethod() == null ? ""
                        : endpoint.httpMethod().toUpperCase(Locale.ROOT))
                + "|" + endpoint.path()
                + "|" + endpoint.controllerName()
                + "#" + endpoint.methodName();
    }
}
