package com.apiscope.core.llm.usage;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * LLM usage counters for the settings dialog:
 *
 * <pre>
 * GET  /apiscope/api/llm/usage        counters per provider/model/capability
 * POST /apiscope/api/llm/usage/reset  clear counters (protected + rate-limited)
 * </pre>
 *
 * <p>Counters only — no prompts, responses, or keys are stored or
 * returned. Token totals are present only where providers reported
 * them; {@code tokenReports} says how many calls reported tokens, so
 * the UI can mark tokens unavailable instead of inventing numbers.
 * The GET matches the status/models read posture.</p>
 */
@RestController
@RequestMapping("/apiscope/api/llm/usage")
public class LlmUsageController {

    private final LlmUsageRecorder recorder;

    public LlmUsageController(LlmUsageRecorder recorder) {
        this.recorder = recorder;
    }

    @GetMapping
    public ResponseEntity<LlmUsageRecorder.Snapshot> usage() {
        return ResponseEntity.ok(recorder.snapshot());
    }

    @PostMapping("/reset")
    public ResponseEntity<?> reset() {
        recorder.reset();
        return ResponseEntity.ok(Map.of(
                "message", "LLM usage counters cleared.",
                "usage", recorder.snapshot()));
    }
}
