package com.apiscope.core.peers;

/**
 * One operator-configured peer service.
 *
 * <p>Trust boundary: peers come only from operator configuration
 * ({@code apiscope.peers} / {@code apiscope.tracing.peers}), never from
 * request input, so fetching them is not a user-controlled SSRF surface.
 * The base URL is still validated (http/https only, no userinfo, query or
 * fragment) and is never logged or returned by any endpoint; only
 * {@link #displayLabel()} is safe to show.</p>
 *
 * @param label        configured label from {@code label=url}, or null
 * @param displayLabel label when configured, otherwise {@code peer-N}
 * @param baseUrl      peer base URL without a trailing slash; internal only
 */
public record PeerConfig(String label, String displayLabel, String baseUrl) {

    /** Identity of a configured peer across refreshes (its base URL). */
    String key() {
        return baseUrl;
    }

    /** Fallback service name for endpoints whose payload names no service. */
    String fallbackServiceName() {
        return displayLabel;
    }

    @Override
    public String toString() {
        // Never include the base URL: it may reveal internal host names.
        return "PeerConfig[label=" + displayLabel + "]";
    }
}
