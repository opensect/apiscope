package com.apiscope.core.aiservice;

/**
 * An AI-service call failed. Carries the HTTP status and stable
 * {@code kind} of the frontend {@code {error, kind}} contract plus a
 * plain-English message. When the Python service answered with its own
 * {@code {error, kind}}, those values are proxied unchanged; when it
 * could not be reached at all (down, misconfigured or disabled in Java),
 * the status is 503 and the kind is {@code ai-service-unavailable}.
 * Messages never contain API keys, the service token, or raw exception
 * text.
 */
public class AiServiceException extends RuntimeException {

    public static final String UNAVAILABLE_KIND = "ai-service-unavailable";
    public static final String UNAVAILABLE_MESSAGE =
            "The APIScope AI service is not reachable right now, so AI "
                    + "features are unavailable. Explorer, API Testing, Flow "
                    + "and graphs still work. Start the AI service (or check "
                    + "apiscope.ai-service.base-url), then try again — no "
                    + "restart of this app is needed.";
    public static final String DISABLED_MESSAGE =
            "AI features are turned off in this app "
                    + "(apiscope.ai-service.enabled=false), so chat and "
                    + "mock-data generation are unavailable. Explorer, API "
                    + "Testing, Flow and graphs still work.";

    private final int status;
    private final String kind;

    public AiServiceException(int status, String kind, String message) {
        super(message);
        this.status = status;
        this.kind = kind == null || kind.isBlank() ? "ai-service-error" : kind;
    }

    public AiServiceException(int status, String kind, String message,
                              Throwable cause) {
        super(message, cause);
        this.status = status;
        this.kind = kind == null || kind.isBlank() ? "ai-service-error" : kind;
    }

    /** Service down / misconfigured: 503 {@code ai-service-unavailable}. */
    public static AiServiceException unavailable(Throwable cause) {
        return new AiServiceException(503, UNAVAILABLE_KIND,
                UNAVAILABLE_MESSAGE, cause);
    }

    /** AI features disabled via {@code apiscope.ai-service.enabled=false}. */
    public static AiServiceException disabled() {
        return new AiServiceException(503, UNAVAILABLE_KIND, DISABLED_MESSAGE);
    }

    public int status() {
        return status;
    }

    public String kind() {
        return kind;
    }
}
