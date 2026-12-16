package com.apiscope.core.testing;

/**
 * Mock data could not be generated. There is no fallback: the LLM is the
 * only generator, so every failure is reported to the caller with a
 * plain-English message (never a secret or stack trace), a stable
 * {@code kind}, and the HTTP status the controller answers with.
 */
public class MockDataException extends RuntimeException {

    /** Failure kinds in the mock-data error contract: {@code {error, kind}}. */
    public enum Kind {
        /** No LLM configured, or its API key is missing. */
        NOT_CONFIGURED("llm-not-configured", 503),
        /** The LLM call itself failed (unreachable, rejected, timed out). */
        LLM_ERROR("llm-error", 502),
        /** The LLM replied, but not with usable, complete mock data. */
        LLM_INVALID("llm-invalid", 502);

        private final String kind;
        private final int status;

        Kind(String kind, int status) {
            this.kind = kind;
            this.status = status;
        }

        public String kind() {
            return kind;
        }

        public int status() {
            return status;
        }
    }

    private final Kind kind;

    public MockDataException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
