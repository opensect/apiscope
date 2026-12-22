package com.apiscope.flow.tracing;

import com.apiscope.flow.guard.EnabledConditions;
import com.apiscope.flow.guard.LoopbackAccessGuard;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Distributed trace views:
 * <pre>
 * GET /apiscope/api/flow/traces/{traceId}  merged local + peer spans (loopback-guarded)
 * GET /apiscope/api/flow/spans/{traceId}   local spans only, for peer collection
 * </pre>
 * The peer endpoint accepts a valid {@code X-ApiScope-Peer-Token} (required
 * when {@code apiscope.tracing.peer-token} is set, constant-time compared)
 * or a loopback caller when no token is configured. These read-only views
 * deliberately do not accept the admin token or a login that the execute
 * endpoints accept — trace-read access is not broadened by that policy.
 * Registered as a bean by the tracing auto-configuration. The
 * {@code @RestController} stereotype is required for Spring MVC to detect
 * the handler methods (a bare {@code @RequestMapping} bean 404s live);
 * {@code @ConditionalOnProperty} keeps component scanning from picking it
 * up when tracing is disabled.
 */
@RestController
@Conditional(EnabledConditions.TracingEnabled.class)
@RequestMapping("/apiscope/api/flow")
public class TraceController {

    private final TracingService tracingService;
    private final PeerCollector peerCollector;
    private final TracingProperties properties;
    private final LoopbackAccessGuard loopbackGuard;

    public TraceController(TracingService tracingService, PeerCollector peerCollector,
                           TracingProperties properties, LoopbackAccessGuard loopbackGuard) {
        this.tracingService = tracingService;
        this.peerCollector = peerCollector;
        this.properties = properties;
        this.loopbackGuard = loopbackGuard;
    }

    @GetMapping("/traces/{traceId}")
    public ResponseEntity<?> trace(@PathVariable String traceId,
                                   HttpServletRequest httpRequest) {
        if (!loopbackGuard.isCallerAllowed(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("error", loopbackGuard.rejectionMessage(),
                            "kind", "forbidden"));
        }
        if (!TraceParent.isValidTraceId(traceId)) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "traceId must be 32 lowercase hex characters.",
                            "kind", "invalid-request"));
        }
        List<Span> local = tracingService.spanStore().byTraceId(traceId);
        PeerCollector.MergedTrace merged = peerCollector.collect(traceId, local);
        if (merged.spans().isEmpty() && !merged.partial()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "No spans found for that trace. It may have "
                            + "aged out of the in-memory span store.",
                            "kind", "not-found"));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("traceId", traceId);
        body.put("spans", merged.spans());
        body.put("services", merged.services());
        body.put("partial", merged.partial());
        body.put("missingPeers", merged.missingPeers());
        return ResponseEntity.ok(body);
    }

    @GetMapping("/spans/{traceId}")
    public ResponseEntity<?> spans(@PathVariable String traceId,
                                   @RequestHeader(value = PeerCollector.PEER_TOKEN_HEADER,
                                           required = false) String peerToken,
                                   HttpServletRequest httpRequest) {
        if (!isPeerCallerAllowed(peerToken, httpRequest)) {
            boolean tokenConfigured = properties.peerToken() != null
                    && !properties.peerToken().isBlank();
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("error", tokenConfigured
                            ? "Peer span access requires a valid "
                                    + PeerCollector.PEER_TOKEN_HEADER
                                    + " header (a peer token is configured, "
                                    + "so loopback alone is not enough)."
                            : "Peer span access requires a loopback caller "
                                    + "(no peer token is configured).",
                            "kind", "forbidden"));
        }
        if (!TraceParent.isValidTraceId(traceId)) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "traceId must be 32 lowercase hex characters.",
                            "kind", "invalid-request"));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("serviceName", tracingService.serviceName());
        body.put("spans", tracingService.spanStore().byTraceId(traceId));
        return ResponseEntity.ok(body);
    }

    /**
     * Valid token alone suffices (peer services are not loopback);
     * loopback alone suffices only when no token is configured.
     */
    private boolean isPeerCallerAllowed(String providedToken, HttpServletRequest httpRequest) {
        String configured = properties.peerToken() == null
                ? null : properties.peerToken().trim();
        boolean tokenConfigured = configured != null && !configured.isBlank();
        if (tokenConfigured && providedToken != null
                && MessageDigest.isEqual(configured.getBytes(StandardCharsets.UTF_8),
                        providedToken.trim().getBytes(StandardCharsets.UTF_8))) {
            return true;
        }
        return !tokenConfigured && loopbackGuard.isCallerAllowed(httpRequest);
    }
}
