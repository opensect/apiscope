package com.apiscope.flow.testing;

import com.apiscope.flow.guard.MutatingAccessGuard;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@code POST /apiscope/api/testing/execute} — runs one real request
 * against the host app itself for the API Testing tab. This is a real
 * request: POST/PUT/PATCH/DELETE can change data in the host app.
 *
 * <p>Protected by default exactly like Flow Tracer execute: loopback
 * caller, valid {@code X-ApiScope-Admin-Token} header, or a logged-in user
 * (unless {@code apiscope.flow.allow-remote-access=true}), SSRF-safe URL
 * building pinned to this application, header allowlists, timeouts and a
 * response size cap. Target 4xx/5xx answers return HTTP 200 with the
 * target's code in {@code status}; only a test that could not run at all is
 * an error (400 invalid, 403 remote/unauthenticated, 429 busy, 502
 * unreachable/timeout). Rate-limited like the other APIScope endpoints.</p>
 */
@RestController
@RequestMapping("/apiscope/api/testing")
public class ApiTestingController {

    private final TestingExecutor executor;
    private final MutatingAccessGuard executeGuard;

    public ApiTestingController(TestingExecutor executor, MutatingAccessGuard executeGuard) {
        this.executor = executor;
        this.executeGuard = executeGuard;
    }

    @PostMapping("/execute")
    public ResponseEntity<?> execute(@RequestBody(required = false) TestingExecuteRequest request,
                                     HttpServletRequest httpRequest) {
        if (!executeGuard.isCallerAllowed(httpRequest)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("error", executeGuard.rejectionMessage()));
        }
        try {
            return ResponseEntity.ok(executor.execute(request));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", ex.getMessage() != null
                            ? ex.getMessage() : "Invalid test request."));
        } catch (TestingExecutionException ex) {
            if ("busy".equals(ex.kind())) {
                return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                        .body(Map.of("error", ex.getMessage()));
            }
            Map<String, String> body = new LinkedHashMap<>();
            body.put("error", ex.getMessage());
            body.put("kind", ex.kind());
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(body);
        }
    }
}
