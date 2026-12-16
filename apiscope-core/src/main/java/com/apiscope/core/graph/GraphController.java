package com.apiscope.core.graph;

import com.apiscope.core.config.ApiScopeProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Read-only graph APIs for the interactive Graph view:
 *
 * <pre>
 * GET /apiscope/api/graph/beans                      bean dependency graph
 * GET /apiscope/api/graph/database                   JPA schema + linked endpoints
 * GET /apiscope/api/graph/traffic?windowMinutes=60   endpoint traffic series
 * </pre>
 *
 * <p>Same posture as {@code /apiscope/api/endpoints}: read-only, cheap
 * (cached graphs, in-memory buckets), excluded from rate limiting
 * because the UI polls them, and never an error response for a host
 * app without JPA or with uninspectable beans — those degrade to
 * partial results with plain-English warnings. Disabled entirely by
 * {@code apiscope.graph.enabled=false}.</p>
 */
@RestController("apiscopeGraphController")
@RequestMapping("/apiscope/api/graph")
@ConditionalOnProperty(name = "apiscope.graph.enabled",
        havingValue = "true", matchIfMissing = true)
public class GraphController {

    /** One week: the largest traffic window the API will serve. */
    static final int MAX_WINDOW_MINUTES = 10_080;

    private final BeanGraphService beanGraphService;
    private final DatabaseSchemaService databaseSchemaService;
    private final TrafficRecorder trafficRecorder;
    private final ApiScopeProperties properties;

    public GraphController(BeanGraphService beanGraphService,
                           DatabaseSchemaService databaseSchemaService,
                           TrafficRecorder trafficRecorder,
                           ApiScopeProperties properties) {
        this.beanGraphService = beanGraphService;
        this.databaseSchemaService = databaseSchemaService;
        this.trafficRecorder = trafficRecorder;
        this.properties = properties;
    }

    @GetMapping("/beans")
    public ResponseEntity<BeanGraphResponse> beans() {
        try {
            return ResponseEntity.ok(beanGraphService.graph());
        } catch (Throwable ex) {
            return ResponseEntity.ok(new BeanGraphResponse(
                    System.currentTimeMillis(), List.of(), List.of(), false,
                    List.of("The bean graph could not be built ("
                            + ex.getClass().getSimpleName() + ").")));
        }
    }

    @GetMapping("/database")
    public ResponseEntity<DatabaseSchemaResponse> database() {
        try {
            return ResponseEntity.ok(databaseSchemaService.schema());
        } catch (Throwable ex) {
            return ResponseEntity.ok(new DatabaseSchemaResponse(
                    false,
                    "The database schema could not be read ("
                            + ex.getClass().getSimpleName() + ").",
                    System.currentTimeMillis(), List.of(), false, List.of()));
        }
    }

    @GetMapping("/traffic")
    public ResponseEntity<TrafficResponse> traffic(
            @RequestParam(name = "windowMinutes", required = false)
            Integer windowMinutes) {
        ApiScopeProperties.Graph graph = properties.graph();
        int window = windowMinutes == null
                ? graph.topologyWindowMinutes() : windowMinutes;
        window = Math.max(1, Math.min(MAX_WINDOW_MINUTES, window));
        long now = System.currentTimeMillis();
        TrafficRecorder.Snapshot snapshot = trafficRecorder.snapshot(window, now);
        return ResponseEntity.ok(new TrafficResponse(
                now, window, graph.topologyWindowOptionsMinutes(),
                trafficRecorder.bucketSeconds(),
                trafficRecorder.retentionBuckets(),
                graph.refreshSeconds(),
                snapshot.truncated(), snapshot.endpoints()));
    }
}
