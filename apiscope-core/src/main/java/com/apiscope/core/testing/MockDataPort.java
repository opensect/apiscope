package com.apiscope.core.testing;

import com.apiscope.core.scanner.ApiEndpointMetadata;

/**
 * Port for mock-data generation (same pattern as
 * {@link com.apiscope.core.port.LlmPort}): the controller depends on this
 * abstraction. The configured LLM is the only generator — there is no
 * fallback — so a missing/failing LLM or an unusable reply raises
 * {@link MockDataException} instead of returning invented values.
 */
public interface MockDataPort {

    /**
     * Generates editable mock inputs for one scanned endpoint. Never sends
     * anything.
     *
     * @throws MockDataException when no LLM is configured, the LLM call
     *                           fails, or its reply is not usable mock data
     */
    MockDataResponse generate(ApiEndpointMetadata endpoint);
}
