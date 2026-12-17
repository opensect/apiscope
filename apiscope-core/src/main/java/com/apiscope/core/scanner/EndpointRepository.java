package com.apiscope.core.scanner;

import java.util.List;

/**
 * Contract for accessing discovered REST endpoints.
 * Implemented by {@link ApiMetadataScanner}. Provide a {@code @Primary @Bean EndpointRepository}
 * to supply endpoints from a custom source (YAML, OpenAPI spec, remote registry).
 */
@FunctionalInterface
public interface EndpointRepository {

    /** Returns an immutable, never-null snapshot of all discovered REST endpoints. */
    List<ApiEndpointMetadata> getScannedEndpoints();

    /**
     * Whether the endpoint scan has finished. Before that,
     * {@link #getScannedEndpoints()} may still be empty even though the
     * app has endpoints, so consumers must not cache derived views.
     * Custom sources are assumed ready.
     */
    default boolean scanCompleted() {
        return true;
    }
}
