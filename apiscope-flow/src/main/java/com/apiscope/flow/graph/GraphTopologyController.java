package com.apiscope.flow.graph;

import com.apiscope.flow.guard.EnabledConditions;
import com.apiscope.flow.guard.LoopbackAccessGuard;
import com.apiscope.flow.tracing.PeerCollector;
import com.apiscope.flow.tracing.Span;
import com.apiscope.flow.tracing.TracingService;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Interactive-graph data, aggregated from the in-memory span store:
 * <pre>
 * GET /apiscope/api/graph/topology?windowMinutes=
 * GET /apiscope/api/graph/node?service=&amp;windowMinutes=
 * GET /apiscope/api/graph/edge-traces?source=&amp;target=&amp;windowMinutes=
 * </pre>
 * Registered as a bean by the tracing auto-configuration, so the
 * endpoints exist only when tracing is enabled (the UI explains the 404
 * otherwise) and disappear when {@code apiscope.graph.enabled=false}.
 * The data is trace-derived, so it keeps the same loopback-only guard as
 * the trace views — the admin token and login accepted by the execute
 * endpoints do not broaden access here. {@code windowMinutes} defaults
 * to {@code apiscope.graph.topology-window-minutes} and is clamped to
 * [1, 10080].
 */
@RestController
@Conditional(EnabledConditions.GraphEnabled.class)
@RequestMapping("/apiscope/api/graph")
public class GraphTopologyController {

    private static final Logger log =
            LoggerFactory.getLogger(GraphTopologyController.class);

    private final TracingService tracingService;
    private final PeerCollector peerCollector;
    private final GraphSettings settings;
    private final LoopbackAccessGuard loopbackGuard;
    private final TopologyAggregator aggregator = new TopologyAggregator();
    private final LongSupplier clock;

    public GraphTopologyController(TracingService tracingService,
                                   PeerCollector peerCollector,
                                   GraphSettings settings,
                                   LoopbackAccessGuard loopbackGuard) {
        this(tracingService, peerCollector, settings, loopbackGuard,
                System::currentTimeMillis);
    }

    GraphTopologyController(TracingService tracingService,
                            PeerCollector peerCollector,
                            GraphSettings settings,
                            LoopbackAccessGuard loopbackGuard,
                            LongSupplier clock) {
        this.tracingService = tracingService;
        this.peerCollector = peerCollector;
        this.settings = settings;
        this.loopbackGuard = loopbackGuard;
        this.clock = clock;
    }

    @GetMapping("/topology")
    public ResponseEntity<?> topology(
            @RequestParam(required = false) String windowMinutes,
            HttpServletRequest httpRequest) {
        if (!loopbackGuard.isCallerAllowed(httpRequest)) return forbidden();
        Integer window = resolveWindow(windowMinutes);
        if (window == null) return badWindow();
        try {
            return ResponseEntity.ok(aggregator.topology(snapshot(), settings,
                    peerCollector.peerLabels(), tracingService.serviceName(),
                    window, clock.getAsLong()));
        } catch (Exception t) {
            return failure("topology", t);
        }
    }

    @GetMapping("/node")
    public ResponseEntity<?> node(
            @RequestParam(required = false) String service,
            @RequestParam(required = false) String windowMinutes,
            HttpServletRequest httpRequest) {
        if (!loopbackGuard.isCallerAllowed(httpRequest)) return forbidden();
        if (service == null || service.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error",
                    "service is required: pass the node id from the topology, "
                            + "for example ?service=billing.",
                    "kind", "invalid-request"));
        }
        Integer window = resolveWindow(windowMinutes);
        if (window == null) return badWindow();
        try {
            return ResponseEntity.ok(aggregator.nodeDetail(snapshot(), settings,
                    peerCollector.peerLabels(), tracingService.serviceName(),
                    service.trim(), window,
                    clock.getAsLong()));
        } catch (Exception t) {
            return failure("node", t);
        }
    }

    @GetMapping("/edge-traces")
    public ResponseEntity<?> edgeTraces(
            @RequestParam(required = false) String source,
            @RequestParam(required = false) String target,
            @RequestParam(required = false) String windowMinutes,
            HttpServletRequest httpRequest) {
        if (!loopbackGuard.isCallerAllowed(httpRequest)) return forbidden();
        if (source == null || source.isBlank()
                || target == null || target.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error",
                    "source and target are required: pass the edge's source "
                            + "service and target node id from the topology.",
                    "kind", "invalid-request"));
        }
        Integer window = resolveWindow(windowMinutes);
        if (window == null) return badWindow();
        try {
            return ResponseEntity.ok(aggregator.edgeTraces(snapshot(), settings,
                    tracingService.serviceName(), source.trim(), target.trim(),
                    window, clock.getAsLong()));
        } catch (Exception t) {
            return failure("edge-traces", t);
        }
    }

    private List<Span> snapshot() {
        return tracingService.spanStore().snapshot();
    }

    /**
     * Resolves the window: blank takes the configured default, a number
     * is clamped to [1, 10080], and anything else returns null so the
     * caller can answer with a plain-English 400.
     */
    private Integer resolveWindow(String windowMinutes) {
        if (windowMinutes == null || windowMinutes.isBlank()) {
            return settings.topologyWindowMinutes();
        }
        try {
            return settings.clampWindowMinutes(
                    Integer.parseInt(windowMinutes.trim()));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private ResponseEntity<?> forbidden() {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("error", loopbackGuard.rejectionMessage(),
                        "kind", "forbidden"));
    }

    private ResponseEntity<?> badWindow() {
        return ResponseEntity.badRequest().body(Map.of("error",
                "windowMinutes must be a whole number of minutes, "
                        + "for example windowMinutes=60.",
                "kind", "invalid-request"));
    }

    /** Aggregation failures degrade to a plain 500, never a stack trace. */
    private ResponseEntity<?> failure(String view, Exception t) {
        log.warn("Graph {} view failed: {}", view, t.toString());
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", "The graph " + view + " view could not be "
                        + "built from the recorded spans. See the server logs "
                        + "for details.", "kind", "internal-error"));
    }
}
