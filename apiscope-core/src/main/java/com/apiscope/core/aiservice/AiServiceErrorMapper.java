package com.apiscope.core.aiservice;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.http.HttpTimeoutException;

/**
 * Maps AI-service answers and transport failures to the client's
 * plain-English error contract: an error answer from the service
 * itself ({error, kind}) is proxied with its own status and kind;
 * unreachable raises 503 ai-service-unavailable; a timeout raises
 * 504 ai-service-timeout. Extracted from AiServiceClient unchanged;
 * the client is the facade.
 */
final class AiServiceErrorMapper {

    private static final Logger log =
            LoggerFactory.getLogger(AiServiceErrorMapper.class);

    private final ObjectMapper mapper;

    AiServiceErrorMapper(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    JsonNode parseBody(String raw) {
        if (raw == null || raw.isBlank()) return mapper.createObjectNode();
        try {
            JsonNode node = mapper.readTree(raw);
            return node == null ? mapper.createObjectNode() : node;
        } catch (JsonProcessingException ex) {
            // A non-JSON answer is not the contract; surface it as a
            // plain error body instead of leaking the raw payload.
            ObjectNode node = mapper.createObjectNode();
            node.put("error", "The AI service returned an answer APIScope "
                    + "could not read. Please try again.");
            node.put("kind", "ai-service-error");
            return node;
        }
    }

    AiServiceException errorFrom(int status, String raw,
                                         String fallbackMessage) {
        JsonNode body = parseBody(raw);
        String message = textOrNull(body.get("error"));
        return new AiServiceException(status, kindOf(body),
                message == null ? fallbackMessage : message);
    }

    static String kindOf(JsonNode body) {
        String kind = body == null ? null : textOrNull(body.get("kind"));
        return kind == null ? "ai-service-error" : kind;
    }

    static String errorMessage(JsonNode body, String fallback) {
        String message = body == null ? null : textOrNull(body.get("error"));
        return message == null ? fallback : message;
    }

    static String textOrNull(JsonNode node) {
        return node != null && node.isTextual() && !node.asText().isBlank()
                ? node.asText() : null;
    }

    AiServiceException mapFailure(Throwable failure) {
        if (failure instanceof AiServiceException ai) return ai;
        if (failure instanceof java.io.UncheckedIOException unchecked
                && unchecked.getCause()
                        instanceof JdkAiServiceTransport
                                .ResponseTooLargeException) {
            return new AiServiceException(502, "ai-service-error",
                    "The AI service sent more data than APIScope accepts "
                            + "(apiscope.ai-service."
                            + "max-stream-response-kb). Please try again.",
                    failure);
        }
        if (failure instanceof HttpTimeoutException) {
            return new AiServiceException(504, "ai-service-timeout",
                    "The APIScope AI service took too long to answer. "
                            + "Please try again.", failure);
        }
        log.debug("[APIScope] AI service call failed ({})",
                failure == null ? "unknown"
                        : failure.getClass().getSimpleName());
        return AiServiceException.unavailable(failure);
    }

    static Throwable unwrap(Throwable failure) {
        Throwable current = failure;
        while (current != null && current.getCause() != null
                && (current instanceof java.util.concurrent.CompletionException
                        || current instanceof java.util.concurrent.ExecutionException)) {
            current = current.getCause();
        }
        return current == null ? failure : current;
    }

}
