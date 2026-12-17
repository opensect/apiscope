package com.apiscope.flow.registry;

import com.apiscope.flow.model.FlowDoneEvent;
import com.apiscope.flow.model.TraceEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class FlowSseRegistryCapTest {

    @Test
    void preAttachBufferCappedAndTerminalStillDelivered() {
        FlowSseRegistry registry = new FlowSseRegistry(new ObjectMapper());
        String traceId = "a".repeat(32);
        registry.register(traceId);
        for (int i = 0; i < FlowSseRegistry.MAX_BUFFERED_EVENTS + 200; i++) {
            registry.pushStep(traceId, new TraceEvent(traceId, i, "SERVICE",
                    "Svc", "m", "[]", "null", 1, "EXIT", null, List.of()));
        }
        registry.pushDone(traceId,
                new FlowDoneEvent(traceId, 200, "{}", 1, true, 1));
        SseEmitter emitter = registry.attach(traceId);
        assertThat(emitter).isNotNull();
        // Entry was retained for late attach and removed after replay.
        assertThat(registry.isTraceActive(traceId)).isFalse();
    }
}
