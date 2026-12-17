package com.apiscope.core.chat;

import com.apiscope.core.ingestor.ApiDocumentIngestor;
import com.apiscope.core.model.ChatRequest;
import com.apiscope.core.model.ChatResponse;
import com.apiscope.core.peers.AggregatedEndpointRepository;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.apiscope.core.scanner.EndpointRepository;
import com.apiscope.core.security.ProtectedEndpoints;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;

/**
 * Exposes APIScope HTTP endpoints. Rate limiting is handled by
 * {@link com.apiscope.core.ratelimit.RateLimitInterceptor}; the protected
 * {@code POST /admin/reindex} check (loopback, admin token, or login) is
 * handled centrally by
 * {@link com.apiscope.core.security.ProtectedEndpointInterceptor}, which
 * answers denials with HTTP 403.
 */
@RestController
@RequestMapping("/apiscope/api")
public class ApiScopeChatController {

    private static final Logger log = LoggerFactory.getLogger(ApiScopeChatController.class);

    /** Header carrying the admin token for protected endpoints. */
    public static final String ADMIN_TOKEN_HEADER = ProtectedEndpoints.ADMIN_TOKEN_HEADER;

    private final EndpointRepository endpointRepository;
    private final ChatPort chatPort;
    private final ApiDocumentIngestor ingestor;
    private final ObjectProvider<AggregatedEndpointRepository> aggregatedProvider;

    @Autowired
    public ApiScopeChatController(EndpointRepository endpointRepository,
                                     ChatPort chatPort,
                                     ApiDocumentIngestor ingestor,
                                     ObjectProvider<AggregatedEndpointRepository> aggregatedProvider) {
        this.endpointRepository = endpointRepository;
        this.chatPort           = chatPort;
        this.ingestor           = ingestor;
        this.aggregatedProvider = aggregatedProvider;
    }

    /** Compatibility constructor without peer aggregation. */
    public ApiScopeChatController(EndpointRepository endpointRepository,
                                     ChatPort chatPort,
                                     ApiDocumentIngestor ingestor) {
        this(endpointRepository, chatPort, ingestor, null);
    }

    @GetMapping("/endpoints")
    public ResponseEntity<List<ApiEndpointMetadata>> listEndpoints() {
        return ResponseEntity.ok(endpointRepository.getScannedEndpoints());
    }

    /**
     * Forces a full re-ingest of all endpoints into the vector store.
     * Synchronous: 200 means the reindex actually completed, 409 means one is
     * already running, 500 means it failed. Rate-limited like the chat
     * endpoints, and protected by default: a remote caller needs a valid
     * {@value #ADMIN_TOKEN_HEADER} header or a login (403 otherwise, from
     * the protection interceptor — there is no token check here any more).
     */
    @PostMapping("/admin/reindex")
    public ResponseEntity<?> reindex() {
        log.info("[APIScope] Manual reindex triggered.");
        try {
            List<ApiEndpointMetadata> endpoints = endpointsForReindex();
            if (endpoints.isEmpty() && aggregatedRepository() != null) {
                // Aggregated set is empty (e.g. last peer removed): a forced
                // reindex refuses empty input, so clear stale documents via
                // the non-forced peer refresh instead.
                aggregatedRepository().refreshPeers();
            } else {
                ingestor.reindex(endpoints);
            }
            return ResponseEntity.ok().build();
        } catch (ApiDocumentIngestor.ReindexAlreadyRunningException ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "A reindex is already in progress."));
        } catch (ApiDocumentIngestor.IngestionException ex) {
            log.error("[APIScope] Manual reindex failed.", ex);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", "Reindex failed. Check the server logs for details."));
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
        return endpointRepository.getScannedEndpoints();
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
            return ResponseEntity.ok(chatPort.answer(request));
        } catch (ChatLlmException ex) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(Map.of("error", ex.getMessage(), "kind", ex.kind()));
        }
    }

    /** Streaming chat via SSE. Events: sources (JSON array, first), token, done, error. */
    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<Flux<ServerSentEvent<String>>> chatStream(
            @Validated @RequestBody ChatRequest request) {

        // Flux.defer: retrieval/LLM setup happens on subscription, so a
        // synchronous failure becomes an SSE error event instead of an
        // HTTP 500 before the stream starts.
        Flux<ServerSentEvent<String>> sseFlux = Flux.defer(() -> chatPort.streamEvents(request))
                .map(event -> ServerSentEvent.<String>builder()
                        .event(event.type()).data(event.data()).build())
                .concatWith(Flux.just(ServerSentEvent.<String>builder()
                        .event("done").data("[DONE]").build()))
                .onErrorResume(ex -> {
                    log.error("[APIScope] Streaming error: {}",
                            ex.getClass().getSimpleName(), ex);
                    return Flux.just(ServerSentEvent.<String>builder()
                            .event("error")
                            .data(ApiScopeChatService.errorJson())
                            .build());
                });

        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body(sseFlux);
    }
}
