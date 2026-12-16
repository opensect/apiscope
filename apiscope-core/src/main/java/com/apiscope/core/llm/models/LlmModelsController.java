package com.apiscope.core.llm.models;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * {@code GET /apiscope/api/llm/models?provider=gemini} — the models the
 * configured API key for that provider can use, with details (display
 * name, token limits, capabilities), so the user can pick exact values
 * for {@code apiscope.llm.chat-model} / {@code apiscope.llm.embedding-model}
 * instead of guessing model names. {@code provider} defaults to the
 * configured chat provider.
 *
 * <p>Access guards match the status endpoint (same-origin UI, no extra
 * token), with one deliberate difference: this endpoint is <b>not</b>
 * excluded from rate limiting, because each call spends a request against
 * the server-side API key. The key itself is never returned or logged.
 * Failures answer {@code {error, kind}} in plain English: 503
 * {@code llm-not-configured} (no provider/key), 502
 * {@code llm-key-rejected} / {@code llm-unreachable} / {@code llm-error}.</p>
 */
@RestController
@RequestMapping("/apiscope/api/llm")
public class LlmModelsController {

    private final LlmModelCatalogService catalogService;

    public LlmModelsController(LlmModelCatalogService catalogService) {
        this.catalogService = catalogService;
    }

    @GetMapping("/models")
    public ResponseEntity<?> models(
            @RequestParam(name = "provider", required = false) String provider) {
        if (provider != null && provider.length() > 50) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "provider is too long."));
        }
        try {
            return ResponseEntity.ok(catalogService.listModels(provider));
        } catch (ModelCatalogException ex) {
            return ResponseEntity.status(ex.kind().status())
                    .body(Map.of("error", ex.getMessage(), "kind", ex.kind().kind()));
        }
    }
}
