package com.apiscope.flow.registry;

import com.apiscope.flow.model.FlowDoneEvent;
import com.apiscope.flow.model.TraceEvent;
import com.apiscope.flow.spi.TraceEmitterProvider;
import com.apiscope.flow.spi.TraceEventSink;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Central registry that maps each {@code traceId} to its {@link SseEmitter} and
 * a queue of events produced before the frontend SSE connection was established.
 *
 * <p>Concurrency / lifecycle rules (H1/H8):
 * <ul>
 *   <li>Host threads never do I/O or serialization under an entry lock:
 *       events are serialized before the lock is taken, enqueued under
 *       the lock (bounded queue), and sent by a per-trace async sender
 *       task that drains the queue in order. A slow/dead SSE client can
 *       therefore never block a host request thread; when the bounded
 *       queue is full, step events are dropped instead.</li>
 *   <li>The registry has a hard cap ({@link #MAX_TRACKED_TRACES}):
 *       finished traces evict first, and registration beyond the cap is
 *       rejected with a plain-English {@link IllegalStateException}
 *       instead of growing without limit.</li>
 *   <li>The per-trace queue is capped by event count and by bytes
 *       ({@link #MAX_BUFFERED_BYTES}); the terminal event always gets
 *       through, evicting oldest steps if needed.</li>
 *   <li>Only one live attach per trace; a trace that finishes before
 *       attach is retained for replay until the retention TTL expires.
 *       Never-attached entries are evicted opportunistically (throttled
 *       sweeps on register/attach/terminal-push; no scheduler).</li>
 *   <li>Tracing must never break the host application: every public
 *       method isolates {@link Throwable} from serialization / emitter
 *       sends and only logs it (registration-cap rejection excepted —
 *       that is a caller-facing, plain-English refusal).</li>
 * </ul>
 */
public class FlowSseRegistry implements TraceEventSink, TraceEmitterProvider {

    private static final Logger log = LoggerFactory.getLogger(FlowSseRegistry.class);

    /** SSE timeout — 60 seconds is generous for any real API chain. */
    private static final long SSE_TIMEOUT_MS = 60_000L;

    /** How long a completed-but-never-attached trace is kept for a late attach. */
    private static final long COMPLETED_RETENTION_MS = 60_000L;

    /** How long a never-attached, never-completed trace is kept before eviction. */
    private static final long ABANDONED_TTL_MS = 300_000L;

    /** Minimum interval between opportunistic TTL sweeps. */
    private static final long SWEEP_INTERVAL_MS = 5_000L;

    /** Max queued step events per trace (pre-attach or slow client). */
    static final int MAX_BUFFERED_EVENTS = 500;

    /** Max queued bytes per trace; terminal events may exceed it alone. */
    static final int MAX_BUFFERED_BYTES = 512 * 1024;

    /** Hard cap on traces tracked at once; registration beyond it rejects. */
    static final int MAX_TRACKED_TRACES = 256;

    private final ObjectMapper objectMapper;
    private final Executor senderExecutor;

    /** Holds per-trace state. */
    private final Map<String, TraceEntry> registry = new ConcurrentHashMap<>();

    /** Serializes register-cap checks so the hard cap cannot be raced. */
    private final Object registerLock = new Object();

    private final AtomicLong lastSweepMillis = new AtomicLong(0L);

    public FlowSseRegistry(ObjectMapper objectMapper) {
        this(objectMapper, Executors.newVirtualThreadPerTaskExecutor());
    }

    FlowSseRegistry(ObjectMapper objectMapper, Executor senderExecutor) {
        this.objectMapper = objectMapper;
        this.senderExecutor = senderExecutor;
    }

    // ── Public API ────────────────────────────────────────────────────────────

    /**
     * Reserve a slot for a new trace. Must be called before
     * {@link #pushStep}/{@link #pushDone} to avoid lost events.
     *
     * @throws IllegalStateException when the hard cap is reached and no
     *                               finished trace can be evicted
     */
    @Override
    public void register(String traceId) {
        maybeSweepExpired();
        synchronized (registerLock) {
            if (registry.containsKey(traceId)) return;
            if (registry.size() >= MAX_TRACKED_TRACES) {
                evictOldestFinished();
            }
            if (registry.size() >= MAX_TRACKED_TRACES) {
                throw new IllegalStateException(
                        "Too many flow traces are already running or waiting "
                                + "to be viewed. Wait a few seconds and try again.");
            }
            registry.putIfAbsent(traceId, new TraceEntry());
        }
    }

    /** Drop a trace slot entirely (e.g. execution could not start). */
    @Override
    public void remove(String traceId) {
        if (traceId == null) return;
        TraceEntry entry = registry.remove(traceId);
        if (entry != null) {
            entry.lock.lock();
            try {
                entry.queue.clear();
                entry.queuedBytes = 0;
                entry.emitter = null;
            } finally {
                entry.lock.unlock();
            }
        }
    }

    /**
     * Attach an SSE emitter to an existing trace slot and replay any queued
     * events (asynchronously, in order). Returns the emitter the controller
     * should return to the browser.
     */
    @Override
    public SseEmitter attach(String traceId) {
        maybeSweepExpired();
        TraceEntry entry = registry.get(traceId);
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        if (entry == null) {
            sendErrorAsync(emitter, "Unknown traceId: " + traceId);
            return emitter;
        }

        boolean schedule = false;
        String rejection = null;
        entry.lock.lock();
        try {
            if (registry.get(traceId) != entry) {
                rejection = "Unknown traceId: " + traceId;
            } else if (entry.emitter != null) {
                // Duplicate attach: reject the newcomer, keep the live stream.
                rejection = "Trace already attached: " + traceId;
            } else {
                entry.emitter = emitter;
                registerCleanup(traceId, entry, emitter);
                if (entry.terminal) {
                    // Finished before attach: replay (incl. terminal) via
                    // the sender, then it completes and cleans up. Drop
                    // the registry slot now so no second attach joins.
                    registry.remove(traceId, entry);
                }
                schedule = markDrainingLocked(entry);
            }
        } finally {
            entry.lock.unlock();
        }
        if (rejection != null) {
            sendErrorAsync(emitter, rejection);
        } else if (schedule) {
            submitSender(traceId, entry);
        }
        return emitter;
    }

    /**
     * Push a {@link TraceEvent} (one intercepted method call). Serialized
     * outside the entry lock, queued under it, sent asynchronously.
     * Events after the terminal event, or beyond the queue caps, drop.
     */
    @Override
    public void pushStep(String traceId, TraceEvent event) {
        try {
            TraceEntry entry = registry.get(traceId);
            if (entry == null || entry.terminal) return;
            QueuedEvent queued = serialise("step", event, false);
            if (queued == null) return;
            boolean schedule;
            entry.lock.lock();
            try {
                if (entry.terminal
                        || entry.queue.size() >= MAX_BUFFERED_EVENTS
                        || entry.queuedBytes + queued.bytes() > MAX_BUFFERED_BYTES) {
                    return;
                }
                entry.queue.addLast(queued);
                entry.queuedBytes += queued.bytes();
                schedule = markDrainingLocked(entry);
            } finally {
                entry.lock.unlock();
            }
            if (schedule) submitSender(traceId, entry);
        } catch (Throwable t) {
            log.warn("Flow SSE: failed to push step for trace {}: {}",
                    traceId, t.toString());
        }
    }

    /** Push the final {@link FlowDoneEvent} and complete the SSE stream. */
    @Override
    public void pushDone(String traceId, FlowDoneEvent event) {
        pushTerminal(traceId, "done", event);
    }

    /** Push an error event and complete the SSE stream. */
    @Override
    public void pushError(String traceId, String message) {
        pushTerminal(traceId, "error",
                Map.of("message", message != null ? message : "Unknown error"));
    }

    /**
     * {@code true} only while a trace is registered and has not reached its
     * terminal event, so arbitrary {@code X-Flow-Trace-Id} headers are ignored.
     */
    @Override
    public boolean isTraceActive(String traceId) {
        if (traceId == null) return false;
        TraceEntry entry = registry.get(traceId);
        return entry != null && !entry.terminal;
    }

    // ── Internals ─────────────────────────────────────────────────────────────

    private void pushTerminal(String traceId, String eventName, Object payload) {
        maybeSweepExpired();
        try {
            TraceEntry entry = registry.get(traceId);
            if (entry == null || entry.terminal) return;
            QueuedEvent queued = serialise(eventName, payload, true);
            if (queued == null) {
                queued = new QueuedEvent(eventName,
                        "{\"message\":\"Flow execution finished.\"}", 38, true);
            }
            boolean schedule;
            entry.lock.lock();
            try {
                if (entry.terminal) return; // first terminal event wins
                entry.terminal = true;
                entry.terminalAtMillis = System.currentTimeMillis();
                // The terminal event always fits: evict oldest steps
                // until count/byte caps allow it (it may exceed the
                // byte cap alone rather than be dropped).
                while (!entry.queue.isEmpty()
                        && (entry.queue.size() >= MAX_BUFFERED_EVENTS
                                || entry.queuedBytes + queued.bytes()
                                        > MAX_BUFFERED_BYTES)) {
                    QueuedEvent evicted = entry.queue.pollFirst();
                    entry.queuedBytes -= evicted.bytes();
                }
                entry.queue.addLast(queued);
                entry.queuedBytes += queued.bytes();
                schedule = markDrainingLocked(entry);
            } finally {
                entry.lock.unlock();
            }
            if (schedule) submitSender(traceId, entry);
        } catch (Throwable t) {
            log.warn("Flow SSE: failed to push '{}' for trace {}: {}",
                    eventName, traceId, t.toString());
        }
    }

    /** Caller holds entry.lock. Returns true when a sender must start. */
    private boolean markDrainingLocked(TraceEntry entry) {
        if (entry.emitter != null && !entry.queue.isEmpty() && !entry.draining) {
            entry.draining = true;
            return true;
        }
        return false;
    }

    private void submitSender(String traceId, TraceEntry entry) {
        try {
            senderExecutor.execute(() -> drainQueue(traceId, entry));
        } catch (Throwable t) {
            entry.lock.lock();
            try {
                entry.draining = false;
            } finally {
                entry.lock.unlock();
            }
            log.warn("Flow SSE: could not start sender for trace {}: {}",
                    traceId, t.toString());
        }
    }

    /**
     * Per-trace async sender: drains the queue in order, doing all I/O
     * outside the entry lock. Exactly one drain task runs per entry at
     * a time (the {@code draining} flag), so events cannot reorder.
     */
    private void drainQueue(String traceId, TraceEntry entry) {
        while (true) {
            QueuedEvent next;
            SseEmitter emitter;
            entry.lock.lock();
            try {
                if (entry.queue.isEmpty() || entry.emitter == null) {
                    entry.draining = false;
                    return;
                }
                next = entry.queue.pollFirst();
                entry.queuedBytes -= next.bytes();
                emitter = entry.emitter;
            } finally {
                entry.lock.unlock();
            }

            boolean sent = sendEvent(emitter, next.eventName(), next.json());
            if (next.terminal() || !sent) {
                entry.lock.lock();
                try {
                    entry.draining = false;
                    if (entry.emitter == emitter) {
                        entry.emitter = null;
                    }
                    if (next.terminal() || !entry.terminal) {
                        // Terminal delivered (or client gone mid-trace):
                        // the slot is done. A failed step send on a
                        // terminal entry keeps the terminal event queued
                        // for a late attach instead.
                        if (next.terminal()) {
                            entry.queue.clear();
                            entry.queuedBytes = 0;
                        }
                        registry.remove(traceId, entry);
                    }
                } finally {
                    entry.lock.unlock();
                }
                if (next.terminal()) {
                    completeQuietly(emitter);
                }
                return;
            }
        }
    }

    private void sendErrorAsync(SseEmitter emitter, String message) {
        try {
            senderExecutor.execute(() -> {
                QueuedEvent queued = serialise("error",
                        Map.of("message", message), true);
                if (queued != null) {
                    sendEvent(emitter, "error", queued.json());
                }
                completeQuietly(emitter);
            });
        } catch (Throwable t) {
            log.debug("Flow SSE: could not send attach error: {}", t.toString());
            completeQuietly(emitter);
        }
    }

    /** Serialize outside any lock; null when serialization fails. */
    private QueuedEvent serialise(String eventName, Object payload,
                                  boolean terminal) {
        try {
            String json = objectMapper.writeValueAsString(payload);
            return new QueuedEvent(eventName, json,
                    json.getBytes(StandardCharsets.UTF_8).length, terminal);
        } catch (Throwable t) {
            log.debug("Flow SSE: failed to serialize event '{}': {}",
                    eventName, t.toString());
            return null;
        }
    }

    /**
     * Timeout/completion/error cleanup for one specific emitter instance.
     * Identity-checked: a stale emitter's cleanup can never disturb a
     * newer stream.
     */
    private void registerCleanup(String traceId, TraceEntry entry,
                                 SseEmitter emitter) {
        Runnable cleanup = () -> {
            entry.lock.lock();
            try {
                if (entry.emitter == emitter) {
                    entry.emitter = null;
                    if (!entry.terminal) {
                        registry.remove(traceId, entry);
                        entry.queue.clear();
                        entry.queuedBytes = 0;
                    }
                }
            } finally {
                entry.lock.unlock();
            }
        };
        emitter.onTimeout(cleanup);
        emitter.onCompletion(cleanup);
        emitter.onError(error -> cleanup.run());
    }

    /** Evict finished entries (oldest first) until there is room. */
    private void evictOldestFinished() {
        List<Map.Entry<String, TraceEntry>> finished = registry.entrySet()
                .stream()
                .filter(entry -> entry.getValue().terminal)
                .sorted(java.util.Comparator.comparingLong(
                        entry -> entry.getValue().terminalAtMillis))
                .toList();
        for (Map.Entry<String, TraceEntry> entry : finished) {
            if (registry.size() < MAX_TRACKED_TRACES) break;
            registry.remove(entry.getKey(), entry.getValue());
        }
    }

    /** Throttled opportunistic eviction of never-attached entries past TTL. */
    private void maybeSweepExpired() {
        long now = System.currentTimeMillis();
        long last = lastSweepMillis.get();
        if (now - last < SWEEP_INTERVAL_MS) return;
        if (!lastSweepMillis.compareAndSet(last, now)) return;

        for (Map.Entry<String, TraceEntry> mapEntry : registry.entrySet()) {
            TraceEntry entry = mapEntry.getValue();
            if (!entry.lock.tryLock()) continue;
            try {
                if (entry.emitter != null) continue;
                boolean expiredCompleted = entry.terminal
                        && now - entry.terminalAtMillis > COMPLETED_RETENTION_MS;
                boolean expiredAbandoned = !entry.terminal
                        && now - entry.createdAtMillis > ABANDONED_TTL_MS;
                if (expiredCompleted || expiredAbandoned) {
                    registry.remove(mapEntry.getKey(), entry);
                    entry.queue.clear();
                    entry.queuedBytes = 0;
                }
            } finally {
                entry.lock.unlock();
            }
        }
    }

    private boolean sendEvent(SseEmitter emitter, String eventName, String json) {
        try {
            emitter.send(SseEmitter.event().name(eventName).data(json));
            return true;
        } catch (Throwable t) {
            log.debug("Flow SSE: failed to send event '{}': {}",
                    eventName, t.toString());
            return false;
        }
    }

    private void completeQuietly(SseEmitter emitter) {
        try {
            emitter.complete();
        } catch (Throwable t) {
            log.debug("Flow SSE: failed to complete emitter: {}", t.toString());
        }
    }

    // ── Inner types ───────────────────────────────────────────────────────────

    private static final class TraceEntry {
        final ReentrantLock lock = new ReentrantLock();
        final ArrayDeque<QueuedEvent> queue = new ArrayDeque<>();
        final long createdAtMillis = System.currentTimeMillis();
        long queuedBytes = 0;
        boolean draining = false;
        volatile SseEmitter emitter = null;
        volatile boolean terminal = false;
        volatile long terminalAtMillis = 0L;
    }

    private record QueuedEvent(String eventName, String json, int bytes,
                               boolean terminal) {}
}
