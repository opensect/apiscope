package com.apiscope.core.chat;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.ingestor.ApiDocumentIngestor;
import com.apiscope.core.model.ChatRequest;
import com.apiscope.core.model.ChatResponse;
import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.apiscope.core.scanner.EndpointRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;

/** Exposes APIScope HTTP endpoints. Rate limiting is handled by {@link com.apiscope.core.ratelimit.RateLimitInterceptor}. */
@RestController
@RequestMapping("/apiscope/api")
public class ApiScopeChatController {

    private static final Logger log = LoggerFactory.getLogger(ApiScopeChatController.class);

    /** Header carrying the admin token for {@code POST /admin/reindex}. */
    public static final String ADMIN_TOKEN_HEADER = "X-ApiScope-Admin-Token";

    private final EndpointRepository endpointRepository;
    private final ChatPort chatPort;
    private final ApiDocumentIngestor ingestor;
    private final ApiScopeProperties properties;

    public ApiScopeChatController(EndpointRepository endpointRepository,
                                     ChatPort chatPort,
                                     ApiDocumentIngestor ingestor,
                                     ApiScopeProperties properties) {
        this.endpointRepository = endpointRepository;
        this.chatPort           = chatPort;
        this.ingestor           = ingestor;
        this.properties         = properties;
        if (!adminTokenConfigured()) {
            log.warn("[APIScope] SECURITY: apiscope.admin-token is not set — POST "
                    + "/apiscope/api/admin/reindex is UNAUTHENTICATED and anyone who can reach "
                    + "this app can trigger a full re-embedding. Set apiscope.admin-token to "
                    + "require the {} header.", ADMIN_TOKEN_HEADER);
        }
    }

    @GetMapping("/endpoints")
    public ResponseEntity<List<ApiEndpointMetadata>> listEndpoints() {
        return ResponseEntity.ok(endpointRepository.getScannedEndpoints());
    }

    /**
     * Forces a full re-ingest of all endpoints into the vector store.
     * Synchronous: 200 means the reindex actually completed, 409 means one is
     * already running, 500 means it failed. Rate-limited like the chat
     * endpoints; when {@code apiscope.admin-token} is configured, a matching
     * {@value #ADMIN_TOKEN_HEADER} header is required (401 otherwise).
     */
    @PostMapping("/admin/reindex")
    public ResponseEntity<?> reindex(
            @RequestHeader(value = ADMIN_TOKEN_HEADER, required = false) String adminToken) {
        if (adminTokenConfigured() && !tokenMatches(adminToken)) {
            log.warn("[APIScope] Rejected unauthenticated reindex attempt.");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Missing or invalid " + ADMIN_TOKEN_HEADER + " header."));
        }
        log.info("[APIScope] Manual reindex triggered.");
        try {
            ingestor.reindex(endpointRepository.getScannedEndpoints());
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

    private boolean adminTokenConfigured() {
        return properties.adminToken() != null && !properties.adminToken().isBlank();
    }

    /** Constant-time comparison so the token cannot be guessed byte-by-byte via timing. */
    private boolean tokenMatches(String provided) {
        if (provided == null) return false;
        return MessageDigest.isEqual(
                properties.adminToken().getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8));
    }

    @PostMapping("/chat")
    public ResponseEntity<ChatResponse> chat(@Validated @RequestBody ChatRequest request) {
        log.debug("[APIScope] Received chat request.");
        return ResponseEntity.ok(chatPort.answer(request));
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
                    log.error("[APIScope] Streaming error: {}", ex.getMessage(), ex);
                    return Flux.just(ServerSentEvent.<String>builder()
                            .event("error")
                            .data("Streaming failed. Please try again.")
                            .build());
                });

        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body(sseFlux);
    }
}
