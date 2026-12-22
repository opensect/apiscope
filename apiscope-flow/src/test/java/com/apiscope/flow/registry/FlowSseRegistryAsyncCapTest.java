package com.apiscope.flow.registry;

import com.apiscope.flow.model.FlowDoneEvent;
import com.apiscope.flow.model.TraceEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FlowSseRegistryAsyncCapTest {

    private TraceEvent step(String traceId, int index, String input) {
        return new TraceEvent(traceId, index, "SERVICE", "Svc", "m",
                input, "null", 1, "EXIT", null, List.of());
    }

    @Test
    void hardCapRejectsAndFinishedTracesEvictFirst() {
        FlowSseRegistry registry = new FlowSseRegistry(
                new ObjectMapper(), Runnable::run);
        for (int i = 0; i < FlowSseRegistry.MAX_TRACKED_TRACES; i++) {
            registry.register(String.format("%032x", i + 1));
        }
        assertThatThrownBy(() -> registry.register("f".repeat(32)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Too many flow traces");

        // Finishing one trace frees a slot by eviction.
        String finished = String.format("%032x", 1);
        registry.pushDone(finished,
                new FlowDoneEvent(finished, 200, "{}", 1, true, 0));
        registry.register("f".repeat(32));
        assertThat(registry.isTraceActive("f".repeat(32))).isTrue();
    }

    @Test
    void sendsAreAsyncAndDoNotBlockThePushingThread() {
        Deque<Runnable> tasks = new ArrayDeque<>();
        Executor manual = tasks::addLast;
        FlowSseRegistry registry = new FlowSseRegistry(new ObjectMapper(), manual);
        String traceId = "a".repeat(32);
        registry.register(traceId);
        registry.attach(traceId);
        // Push returns immediately; the send is queued for the sender.
        registry.pushStep(traceId, step(traceId, 0, "[]"));
        registry.pushDone(traceId,
                new FlowDoneEvent(traceId, 200, "{}", 1, true, 1));
        assertThat(tasks).isNotEmpty();
        while (!tasks.isEmpty()) {
            tasks.pollFirst().run();
        }
        assertThat(registry.isTraceActive(traceId)).isFalse();
    }

    @Test
    void byteCapBoundsQueueAndTerminalStillFits() throws Exception {
        FlowSseRegistry registry = new FlowSseRegistry(
                new ObjectMapper(), Runnable::run);
        String traceId = "b".repeat(32);
        registry.register(traceId);
        String big = "\"" + "x".repeat(10_000) + "\"";
        for (int i = 0; i < 200; i++) {
            registry.pushStep(traceId, step(traceId, i, big));
        }
        assertThat(queuedBytes(registry, traceId))
                .isLessThanOrEqualTo(FlowSseRegistry.MAX_BUFFERED_BYTES);
        registry.pushDone(traceId,
                new FlowDoneEvent(traceId, 200, "{}", 1, true, 1));
        assertThat(queuedBytes(registry, traceId))
                .isLessThanOrEqualTo(FlowSseRegistry.MAX_BUFFERED_BYTES);
    }

    @SuppressWarnings("unchecked")
    private long queuedBytes(FlowSseRegistry registry, String traceId)
            throws Exception {
        Field registryField = FlowSseRegistry.class.getDeclaredField("registry");
        registryField.setAccessible(true);
        Map<String, Object> map =
                (Map<String, Object>) registryField.get(registry);
        Object entry = map.get(traceId);
        Field bytesField = entry.getClass().getDeclaredField("queuedBytes");
        bytesField.setAccessible(true);
        return bytesField.getLong(entry);
    }
}
