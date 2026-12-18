package com.apiscope.core.aiservice;

import com.apiscope.core.config.ApiScopeProperties;

import java.net.URI;

/** Static endpoint for external/disabled modes and manual test wiring. */
final class ExternalAiServiceEndpointProvider
        implements AiServiceEndpointProvider {

    private final Snapshot snapshot;

    ExternalAiServiceEndpointProvider(ApiScopeProperties.AiService settings) {
        var mode = settings.effectiveMode();
        if (mode == ApiScopeProperties.AiService.Mode.DISABLED) {
            snapshot = new Snapshot(false, mode, State.DISABLED, null, null,
                    AiServiceException.DISABLED_MESSAGE);
        } else if (mode == ApiScopeProperties.AiService.Mode.EMBEDDED) {
            // Manual construction without the Spring-managed embedded
            // manager (unit tests): there is no child process to call.
            snapshot = new Snapshot(true, mode, State.UNAVAILABLE, null, null,
                    AiServiceException.UNAVAILABLE_MESSAGE);
        } else {
            URI uri = parse(settings.baseUrl());
            snapshot = new Snapshot(true, mode,
                    uri == null ? State.UNAVAILABLE : State.EXTERNAL,
                    uri, settings.token(),
                    uri == null ? AiServiceException.UNAVAILABLE_MESSAGE : null);
        }
    }

    @Override
    public Snapshot snapshot() {
        return snapshot;
    }

    static URI parse(String baseUrl) {
        try {
            URI uri = URI.create(baseUrl);
            String scheme = uri.getScheme();
            return uri.getHost() != null
                    && ("http".equals(scheme) || "https".equals(scheme))
                    ? uri : null;
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
