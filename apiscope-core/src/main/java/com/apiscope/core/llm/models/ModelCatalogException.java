package com.apiscope.core.llm.models;

import org.springframework.http.HttpStatus;

/**
 * A list-models failure with a plain-English message safe to show in the
 * UI: it names what to fix (which env var to set, check the key, retry)
 * and never contains an API key, upstream response body, or stack detail.
 * Mirrors the {@code {error, kind}} shape of the mock-data endpoint.
 */
public class ModelCatalogException extends RuntimeException {

    /** Failure category, with the HTTP status APIScope answers with. */
    public enum Kind {
        /** No provider selected / unknown provider / catalogue unavailable. */
        NOT_CONFIGURED(HttpStatus.SERVICE_UNAVAILABLE, "llm-not-configured"),
        /** Provider rejected the API key (upstream 400/401/403). */
        KEY_REJECTED(HttpStatus.BAD_GATEWAY, "llm-key-rejected"),
        /** Provider could not be reached (network error or timeout). */
        UNREACHABLE(HttpStatus.BAD_GATEWAY, "llm-unreachable"),
        /** Provider answered with an error (upstream 429/5xx, bad payload). */
        UPSTREAM_ERROR(HttpStatus.BAD_GATEWAY, "llm-error");

        private final HttpStatus status;
        private final String kind;

        Kind(HttpStatus status, String kind) {
            this.status = status;
            this.kind = kind;
        }

        public HttpStatus status() { return status; }
        public String kind() { return kind; }
    }

    private final Kind kind;

    public ModelCatalogException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
