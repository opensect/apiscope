package com.apiscope.core.chat;

import com.apiscope.core.aiservice.AiServiceClient;
import com.apiscope.core.aiservice.AiServiceException;
import com.apiscope.core.aiservice.DocumentSyncService;
import com.apiscope.core.config.JsonEscapes;
import com.apiscope.core.model.ChatRequest;
import com.apiscope.core.peers.AggregatedEndpointRepository;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.apiscope.core.scanner.EndpointRepository;
import com.apiscope.core.security.ProtectedEndpoints;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.Map;

/**
 * Exposes APIScope HTTP endpoints. Chat and reindex are thin proxies to
 * the separate AI service (see {@link AiServiceClient}); endpoint
 * listing is served from the local scan. Rate limiting is handled by
 * {@link com.apiscope.core.ratelimit.RateLimitInterceptor}; the
 * protected {@code POST /admin/reindex} check (loopback, admin token,
 * or login) is handled centrally by
 * {@link com.apiscope.core.security.ProtectedEndpointInterceptor},
 * which answers denials with HTTP 403.
 */
@RestController
@RequestMapping("/apiscope/api")
public class ApiScopeChatController {

    private static final Logger log = LoggerFactory.getLogger(ApiScopeChatController.class);

    /** Header carrying the admin token for protected endpoints. */
    public static final String ADMIN_TOKEN_HEADER = ProtectedEndpoints.ADMIN_TOKEN_HEADER;

    private final EndpointRepository endpointRepository;
    private final AiServiceClient aiService;
    private final DocumentSyncService documentSync;
    private final ObjectProvider<AggregatedEndpointRepository> aggregatedProvider;

    @Autowired
    public ApiScopeChatController(EndpointRepository endpointRepository,
                                     AiServiceClient aiService,
                                     DocumentSyncService documentSync,
                                     ObjectProvider<AggregatedEndpointRepository> aggregatedProvider) {
        this.endpointRepository = endpointRepository;
        this.aiService          = aiService;
        this.documentSync       = documentSync;
        this.aggregatedProvider = aggregatedProvider;
    }

    /** Compatibility constructor without peer aggregation. */
    public ApiScopeChatController(EndpointRepository endpointRepository,
                                     AiServiceClient aiService,
                                     DocumentSyncService documentSync) {
        this(endpointRepository, aiService, documentSync, null);
    }

    @GetMapping("/endpoints")
    public ResponseEntity<List<ApiEndpointMetadata>> listEndpoints() {
        return ResponseEntity.ok(endpointRepository.getScannedEndpoints());
    }

    /**
     * Pushes the current endpoint documents to the AI service and asks
     * it to re-index. 200 means the service accepted the documents and
     * the reindex (indexing itself is asynchronous there; watch
     * {@code GET /status}). A down/disabled AI service answers 503
     * {@code ai-service-unavailable}; the service's own
     * {@code {error, kind}} is proxied otherwise. Rate-limited like
     * chat and protected by default.
     */
    @PostMapping("/admin/reindex")
    public ResponseEntity<?> reindex() {
        log.info("[APIScope] Manual reindex triggered.");
        try {
            List<ApiEndpointMetadata> endpoints = endpointsForReindex();
            if (endpoints.isEmpty() && aggregatedRepository() != null) {
                // Aggregated set is empty (e.g. last peer removed):
                // this manual reindex explicitly clears the AI
                // service's documents. Background sync never does
                // this on its own (an empty scan must not wipe the
                // index), so the clear is a separate explicit call.
                aggregatedRepository().refreshPeers();
                documentSync.clearDocuments();
                return ResponseEntity.ok().build();
            }
            documentSync.reindex(endpoints);
            return ResponseEntity.ok().build();
        } catch (AiServiceException ex) {
            return ResponseEntity.status(ex.status())
                    .body(Map.of("error", ex.getMessage(),
                            "kind", ex.kind()));
        }
    }

    /**
     * Endpoints to reindex: peer endpoints are re-fetched first (when
     * aggregation is configured) so a manual reindex also picks up peer
     * changes and drops removed peers. Peer failures keep last-known
     * endpoints and never fail the reindex by themselves.
     */
    private List<ApiEndpointMetadata> endpointsForReindex() {
        AggregatedEndpointRepository aggregated = aggregatedRepository();
        if (aggregated != null) {
            try {
                return aggregated.refreshPeerEndpoints();
            } catch (RuntimeException ex) {
                log.warn("[APIScope] Peer refresh before reindex failed ({}); "
                        + "reindexing last-known endpoints.", ex.getClass().getSimpleName());
            }
        }
        List<ApiEndpointMetadata> endpoints =
                endpointRepository.getScannedEndpoints();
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

    @PostMapping("/chat")
    public ResponseEntity<?> chat(@Validated @RequestBody ChatRequest request) {
        log.debug("[APIScope] Received chat request.");
        try {
            return ResponseEntity.ok(aiService.chat(request));
        } catch (AiServiceException ex) {
            return ResponseEntity.status(ex.status())
                    .body(Map.of("error", ex.getMessage(),
                            "kind", ex.kind()));
        }
    }

    /**
     * Streaming chat via SSE, passed through from the AI service.
     * Events: sources (JSON array, first), token, error, and the
     * closing done appended here when the stream completes.
     */
    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chatStream(@Validated @RequestBody ChatRequest request) {
        SseEmitter emitter = new SseEmitter(
                aiService.streamTimeoutSeconds() * 1000L);
        AtomicReference<Runnable> cancel = new AtomicReference<>(() -> {});
        var finished = new java.util.concurrent.atomic.AtomicBoolean();
        emitter.onCompletion(() -> cancel.get().run());
        emitter.onTimeout(() -> cancel.get().run());
        emitter.onError(error -> cancel.get().run());
        cancel.set(aiService.chatStream(request,
                new AiServiceClient.StreamListener() {
                    @Override
                    public void onEvent(
                            com.apiscope.core.model.ChatStreamEvent event) {
                        send(emitter, event.type(), event.data());
                    }

                    @Override
                    public void onError(AiServiceException ex) {
                        log.warn("[APIScope] Streaming chat failed ({}).",
                                ex.kind());
                        if (finished.compareAndSet(false, true)) {
                            send(emitter, "error",
                                    "{\"error\":\""
                                            + JsonEscapes.escape(
                                                    ex.getMessage())
                                            + "\",\"kind\":\""
                                            + JsonEscapes.escape(ex.kind())
                                            + "\"}");
                            // Always close with done, exactly like
                            // the success path, so clients have one
                            // termination signal to wait for.
                            send(emitter, "done", "[DONE]");
                        }
                        emitter.complete();
                    }

                    @Override
                    public void onComplete() {
                        if (finished.compareAndSet(false, true)) {
                            send(emitter, "done", "[DONE]");
                        }
                        emitter.complete();
                    }
                }));
        return emitter;
    }

    private void send(SseEmitter emitter, String event, String data) {
        try {
            emitter.send(SseEmitter.event().name(event).data(data));
        } catch (IOException | RuntimeException ex) {
            // Client went away mid-stream; completing triggers the
            // cancel handle registered above.
            emitter.completeWithError(ex);
        }
    }
}
