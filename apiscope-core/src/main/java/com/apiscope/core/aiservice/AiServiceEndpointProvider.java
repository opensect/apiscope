package com.apiscope.core.aiservice;

import com.apiscope.core.config.ApiScopeProperties;

import java.net.URI;

/**
 * Where the Python AI service currently lives. External mode is a static
 * configured endpoint; embedded mode is a child process whose port and
 * token are chosen per launch, so callers must ask for a fresh snapshot
 * instead of caching a base URL at construction time.
 */
public interface AiServiceEndpointProvider {

    enum State {
        STARTING, READY, UNAVAILABLE, EXTERNAL, DISABLED;

        public String wireName() {
            return name().toLowerCase();
        }
    }

    /** Immutable endpoint view; token is never logged or returned by APIs. */
    record Snapshot(boolean enabled,
                    ApiScopeProperties.AiService.Mode mode,
                    State state,
                    URI baseUri,
                    String token,
                    String message) {
        public boolean hasEndpoint() {
            return enabled && baseUri != null;
        }

        /** Never renders the token (records would print it verbatim). */
        @Override
        public String toString() {
            return "Snapshot[enabled=" + enabled + ", mode=" + mode
                    + ", state=" + state + ", baseUri=" + baseUri
                    + ", token=" + (token == null ? "unset" : "***")
                    + ", message=" + message + "]";
        }
    }

    Snapshot snapshot();

    /** Starts embedded mode when lazy; no-op for external/disabled/eager. */
    default void ensureStarted() {
    }

}
