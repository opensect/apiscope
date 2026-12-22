package com.apiscope.core.aiservice;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Frontend LLM-settings endpoints, proxied to the AI service with paths
 * and response shapes unchanged:
 *
 * <pre>
 * GET  /apiscope/api/llm/models?provider=gemini   models a key can use
 * POST /apiscope/api/llm/models                   {provider, apiKey} — entered key
 * GET  /apiscope/api/llm/config                   effective chat/embedding config
 * POST /apiscope/api/llm/config/chat              {provider, model, apiKey}
 * POST /apiscope/api/llm/config/embedding         {provider, model, apiKey} + reindex
 * POST /apiscope/api/llm/config/chat/clear
 * POST /apiscope/api/llm/config/embedding/clear   + reindex
 * GET  /apiscope/api/llm/usage                    usage counters
 * POST /apiscope/api/llm/usage/reset
 * </pre>
 *
 * <p>API keys travel only in POST bodies, are forwarded to the AI
 * service, and are never stored, logged or echoed by Java. The POSTs
 * keep their protection-by-default and rate-limit semantics (see
 * {@link com.apiscope.core.security.ProtectedEndpoints}); the GETs match
 * the status read posture, except model listing which stays
 * rate-limited because it spends a request against the configured key.
 * Errors are {@code {error, kind}}: the AI service's own when it
 * answered, 503 {@code ai-service-unavailable} when it did not.</p>
 *
 * <p>An embedding change re-indexes in the background inside the AI
 * service itself (its apply/clear answer carries
 * {@code reindexTriggered}); Java must not trigger a second reindex.
 * Index state stays visible through
 * {@code GET /apiscope/api/status}.</p>
 */
@RestController
@RequestMapping("/apiscope/api/llm")
public class AiServiceProxyController {

    /** Apply request; blank model/key keep the service-side values. */
    public record ApplyRequest(String provider, String model, String apiKey) {
        @Override
        public String toString() {
            return "ApplyRequest[provider=" + provider + ", model=" + model
                    + ", apiKey=" + (apiKey == null ? "null" : "***") + "]";
        }
    }

    /** Model listing with a key entered in the UI but not yet saved. */
    public record ModelsRequest(String provider, String apiKey) {
        @Override
        public String toString() {
            return "ModelsRequest[provider=" + provider
                    + ", apiKey=" + (apiKey == null ? "null" : "***") + "]";
        }
    }

    private final AiServiceClient client;

    public AiServiceProxyController(AiServiceClient client) {
        this.client = client;
    }

    @GetMapping("/models")
    public ResponseEntity<?> models(
            @RequestParam(name = "provider", required = false) String provider) {
        ResponseEntity<?> invalid = validateProvider(provider);
        if (invalid != null) return invalid;
        return proxy(() -> client.models(provider));
    }

    @PostMapping("/models")
    public ResponseEntity<?> modelsWithEnteredKey(
            @RequestBody(required = false) ModelsRequest request) {
        String provider = request == null ? null : request.provider();
        String apiKey = request == null ? null : request.apiKey();
        ResponseEntity<?> invalid = validateProvider(provider);
        if (invalid != null) return invalid;
        invalid = validateApiKey(apiKey);
        if (invalid != null) return invalid;
        return proxy(() -> client.models(provider, apiKey));
    }

    @GetMapping("/config")
    public ResponseEntity<?> config() {
        return proxy(client::config);
    }

    @PostMapping("/config/chat")
    public ResponseEntity<?> applyChat(
            @RequestBody(required = false) ApplyRequest request) {
        ResponseEntity<?> invalid = validateApply(request);
        if (invalid != null) return invalid;
        return proxy(() -> client.applyConfig("chat",
                request == null ? null : request.provider(),
                request == null ? null : request.model(),
                request == null ? null : request.apiKey()));
    }

    @PostMapping("/config/embedding")
    public ResponseEntity<?> applyEmbedding(
            @RequestBody(required = false) ApplyRequest request) {
        ResponseEntity<?> invalid = validateApply(request);
        if (invalid != null) return invalid;
        return proxy(() -> client.applyConfig("embedding",
                request == null ? null : request.provider(),
                request == null ? null : request.model(),
                request == null ? null : request.apiKey()));
    }

    @PostMapping("/config/chat/clear")
    public ResponseEntity<?> clearChat() {
        return proxy(() -> client.clearConfig("chat"));
    }

    @PostMapping("/config/embedding/clear")
    public ResponseEntity<?> clearEmbedding() {
        return proxy(() -> client.clearConfig("embedding"));
    }

    @GetMapping("/usage")
    public ResponseEntity<?> usage() {
        return proxy(client::usage);
    }

    @PostMapping("/usage/reset")
    public ResponseEntity<?> resetUsage() {
        return proxy(client::resetUsage);
    }

    // ------------------------------------------------------------------

    private interface Call {
        AiServiceClient.Result run();
    }

    private ResponseEntity<?> proxy(Call call) {
        try {
            AiServiceClient.Result result = call.run();
            return ResponseEntity.status(result.status())
                    .body((JsonNode) result.body());
        } catch (AiServiceException ex) {
            return ResponseEntity.status(ex.status())
                    .body(Map.of("error", ex.getMessage(),
                            "kind", ex.kind()));
        }
    }

    private ResponseEntity<?> validateApply(ApplyRequest request) {
        if (request == null) return null;
        ResponseEntity<?> invalid = validateProvider(request.provider());
        if (invalid != null) return invalid;
        if (request.model() != null && request.model().length() > 200) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "model is too long.",
                            "kind", "validation"));
        }
        return validateApiKey(request.apiKey());
    }

    private ResponseEntity<?> validateProvider(String provider) {
        if (provider != null && provider.length() > 50) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "provider is too long.",
                            "kind", "validation"));
        }
        return null;
    }

    private ResponseEntity<?> validateApiKey(String apiKey) {
        if (apiKey != null && apiKey.length() > 4096) {
            return ResponseEntity.badRequest().body(Map.of("error",
                    "The API key is too long. Check you pasted only the key.",
                    "kind", "validation"));
        }
        return null;
    }
}
