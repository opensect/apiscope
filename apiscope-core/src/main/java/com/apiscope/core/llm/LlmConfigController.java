package com.apiscope.core.llm;

import com.apiscope.core.ingestor.ApiDocumentIngestor;
import com.apiscope.core.peers.AggregatedEndpointRepository;
import com.apiscope.core.port.LlmPort;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.apiscope.core.scanner.EndpointRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Runtime LLM configuration from the UI:
 *
 * <pre>
 * GET  /apiscope/api/llm/config              effective chat/embedding config + providers
 * POST /apiscope/api/llm/config/chat         {provider, model, apiKey} — apply chat override
 * POST /apiscope/api/llm/config/embedding    {provider, model, apiKey} — apply + reindex
 * POST /apiscope/api/llm/config/chat/clear   revert chat to properties/host
 * POST /apiscope/api/llm/config/embedding/clear  revert embedding + reindex
 * </pre>
 *
 * <p>Keys are accepted only in POST bodies (never URLs), held in memory
 * only, and never returned — responses carry {@code apiKeyConfigured}
 * booleans. The POSTs are protected by default (loopback, admin token,
 * or authenticated user) and rate-limited like reindex; the GET matches
 * the status/models read posture. Embedding changes trigger a background
 * reindex because existing vectors came from the previous model; index
 * state stays visible through {@code GET /apiscope/api/status} and the
 * in-chat banner. Restarting the app clears runtime configuration.</p>
 */
@RestController
@RequestMapping("/apiscope/api/llm/config")
public class LlmConfigController {

    private static final Logger log = LoggerFactory.getLogger(LlmConfigController.class);

    /** Apply request; blank model = provider default, blank key = keep configured key. */
    public record ApplyRequest(String provider, String model, String apiKey) {
        @Override
        public String toString() {
            return "ApplyRequest[provider=" + provider + ", model=" + model
                    + ", apiKey=" + (apiKey == null ? "null" : "***") + "]";
        }
    }

    private final RuntimeLlmConfig runtimeConfig;
    private final ObjectProvider<LlmPort> llmPortProvider;
    private final EndpointRepository endpointRepository;
    private final ApiDocumentIngestor ingestor;
    private final ObjectProvider<AggregatedEndpointRepository> aggregatedProvider;

    @Autowired
    public LlmConfigController(RuntimeLlmConfig runtimeConfig,
                               ObjectProvider<LlmPort> llmPortProvider,
                               EndpointRepository endpointRepository,
                               ApiDocumentIngestor ingestor,
                               ObjectProvider<AggregatedEndpointRepository> aggregatedProvider) {
        this.runtimeConfig = runtimeConfig;
        this.llmPortProvider = llmPortProvider;
        this.endpointRepository = endpointRepository;
        this.ingestor = ingestor;
        this.aggregatedProvider = aggregatedProvider;
    }

    @GetMapping
    public ResponseEntity<RuntimeLlmConfig.ConfigView> config() {
        return ResponseEntity.ok(runtimeConfig.view(initialChatBeanPresent()));
    }

    @PostMapping("/chat")
    public ResponseEntity<?> applyChat(@RequestBody(required = false) ApplyRequest request) {
        try {
            RuntimeLlmConfig.SideView side = runtimeConfig.applyChat(
                    request == null ? null : request.provider(),
                    request == null ? null : request.model(),
                    request == null ? null : request.apiKey());
            return ResponseEntity.ok(Map.of(
                    "side", side,
                    "message", "Chat is now using " + side.provider()
                            + " (" + side.model() + "). This is kept in memory "
                            + "only — restarting the app reverts to the "
                            + "configured properties."));
        } catch (RuntimeLlmConfig.LlmConfigException ex) {
            return error(ex);
        }
    }

    @PostMapping("/embedding")
    public ResponseEntity<?> applyEmbedding(
            @RequestBody(required = false) ApplyRequest request) {
        try {
            RuntimeLlmConfig.SideView side = runtimeConfig.applyEmbedding(
                    request == null ? null : request.provider(),
                    request == null ? null : request.model(),
                    request == null ? null : request.apiKey());
            triggerReindex();
            return ResponseEntity.ok(Map.of(
                    "side", side,
                    "reindexTriggered", true,
                    "message", "Embeddings are now using " + side.provider()
                            + " (" + side.model() + "). Reindexing in the "
                            + "background — AI Chat shows the index state. "
                            + "Kept in memory only; restart reverts to "
                            + "properties."));
        } catch (RuntimeLlmConfig.LlmConfigException ex) {
            return error(ex);
        }
    }

    @PostMapping("/chat/clear")
    public ResponseEntity<?> clearChat() {
        try {
            RuntimeLlmConfig.SideView side =
                    runtimeConfig.clearChat(initialChatBeanPresent());
            return ResponseEntity.ok(Map.of(
                    "side", side,
                    "message", "Runtime chat configuration cleared — the "
                            + "property/host configuration applies again."));
        } catch (RuntimeLlmConfig.LlmConfigException ex) {
            return error(ex);
        }
    }

    @PostMapping("/embedding/clear")
    public ResponseEntity<?> clearEmbedding() {
        try {
            RuntimeLlmConfig.SideView side = runtimeConfig.clearEmbedding();
            triggerReindex();
            return ResponseEntity.ok(Map.of(
                    "side", side,
                    "reindexTriggered", true,
                    "message", "Runtime embedding configuration cleared — "
                            + "reindexing with the property/host embedding "
                            + "model in the background."));
        } catch (RuntimeLlmConfig.LlmConfigException ex) {
            return error(ex);
        }
    }

    private ResponseEntity<?> error(RuntimeLlmConfig.LlmConfigException ex) {
        return ResponseEntity.status(ex.status())
                .body(Map.of("error", ex.getMessage(), "kind", "llm-config"));
    }

    private boolean initialChatBeanPresent() {
        try {
            return llmPortProvider.getIfAvailable() != null;
        } catch (RuntimeException ex) {
            return true;
        }
    }

    /**
     * Background reindex after an embedding change. Waits for any ingest
     * already running (which may have embedded some documents with the
     * previous model) so the final index is single-model. Failures land
     * in the ingest status the UI already shows; they never fail the
     * config request that already succeeded.
     */
    private void triggerReindex() {
        Thread.ofVirtual().name("apiscope-llm-config-reindex").start(() -> {
            try {
                while (ingestor.ingestStatus().inProgress()) {
                    Thread.sleep(500);
                }
                List<ApiEndpointMetadata> endpoints = endpointsForReindex();
                if (endpoints.isEmpty() && aggregatedRepository() != null) {
                    aggregatedRepository().refreshPeers();
                } else if (!endpoints.isEmpty()) {
                    ingestor.reindex(endpoints);
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException ex) {
                log.warn("[APIScope] Reindex after embedding change failed ({}); "
                                + "index state is visible in AI Chat / status.",
                        ex.getClass().getSimpleName());
            }
        });
    }

    /** Peer endpoints re-fetched first, mirroring manual reindex. */
    private List<ApiEndpointMetadata> endpointsForReindex() {
        AggregatedEndpointRepository aggregated = aggregatedRepository();
        if (aggregated != null) {
            try {
                return aggregated.refreshPeerEndpoints();
            } catch (RuntimeException ex) {
                log.warn("[APIScope] Peer refresh before reindex failed ({}); "
                        + "reindexing last-known endpoints.",
                        ex.getClass().getSimpleName());
            }
        }
        List<ApiEndpointMetadata> endpoints = endpointRepository.getScannedEndpoints();
        return endpoints == null ? List.of() : endpoints;
    }

    private AggregatedEndpointRepository aggregatedRepository() {
        if (aggregatedProvider == null) return null;
        try {
            return aggregatedProvider.getIfAvailable();
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
