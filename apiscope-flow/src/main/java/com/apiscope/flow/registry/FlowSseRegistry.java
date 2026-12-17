package com.apiscope.flow.registry;

import com.apiscope.flow.model.FlowDoneEvent;
import com.apiscope.flow.model.TraceEvent;
import com.apiscope.flow.spi.TraceEmitterProvider;
import com.apiscope.flow.spi.TraceEventSink;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Central registry that maps each {@code traceId} to its {@link SseEmitter} and
 * a buffer of events produced before the frontend SSE connection was established.
 *
 * <p>Flow:
 * <ol>
 *   <li>{@link #register} — called by {@code FlowController} before async execution starts.</li>
 *   <li>{@link #attach}   — called when {@code GET /trace/{id}} opens the SSE stream;
 *                           replays buffered events immediately so the frontend never misses steps.</li>
 *   <li>{@link #pushStep} — called by {@code FlowAspect} for each intercepted method call.</li>
 *   <li>{@link #pushDone} — called by {@code FlowExecutorService} when the HTTP call completes.</li>
 *   <li>{@link #pushError}— called by {@code FlowExecutorService} on a network / fatal error.</li>
 * </ol>
 *
 * <p>Concurrency / lifecycle rules:
 * <ul>
 *   <li>Each entry has its own lock. Attach (including replay), step pushes and
 *       terminal pushes are mutually exclusive per trace, so events can neither
 *       be lost nor reordered around the moment the browser connects.</li>
 *   <li>Events are buffered only until the first attach; the buffer is drained
 *       and cleared on replay, so a live stream does not retain every event.</li>
 *   <li>A trace that finishes before the browser attaches is retained (with its
 *       buffered events, including the terminal event) until attach replays it
 *       or the retention TTL expires — a fast endpoint no longer races the
 *       frontend's {@code EventSource} connection.</li>
 *   <li>Only one live attach per trace: a second attach while a stream is live
 *       is rejected with an error event and does not disturb the live stream.
 *       Emitter cleanup callbacks only remove the entry if the emitter they
 *       belong to is still the stored one (identity check).</li>
 *   <li>Never-attached entries are evicted opportunistically: completed traces
 *       after {@link #COMPLETED_RETENTION_MS}, abandoned traces after
 *       {@link #ABANDONED_TTL_MS}. There is no scheduler dependency; sweeps run
 *       (throttled) on register/attach/terminal-push.</li>
 *   <li>Tracing must never break the host application: every public method
 *       isolates {@link Throwable} from serialization / emitter sends and only
 *       logs it.</li>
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

    /**
     * Max pre-attach step events buffered per trace. Further steps are
     * dropped (the terminal event always gets through, evicting the
     * oldest buffered step if needed) so a method-heavy endpoint
     * cannot grow the buffer without limit before the browser attaches.
     */
    static final int MAX_BUFFERED_EVENTS = 500;

    /** Max traces tracked at once; oldest finished traces evict first. */
    static final int MAX_TRACKED_TRACES = 1_000;

    private final ObjectMapper objectMapper;

    /** Holds per-trace state. */
    private final Map<String, TraceEntry> registry = new ConcurrentHashMap<>();

    private final AtomicLong lastSweepMillis = new AtomicLong(0L);

    public FlowSseRegistry(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    // ── Public API ────────────────────────────────────────────────────────────

    /**
     * Reserve a slot for a new trace. Must be called before
     * {@link #pushStep}/{@link #pushDone} to avoid lost events.
     */
    @Override
    public void register(String traceId) {
        maybeSweepExpired();
        if (registry.size() >= MAX_TRACKED_TRACES
                && !registry.containsKey(traceId)) {
            evictOldestFinished();
        }
        // 32-hex trace ids make collisions practically impossible; putIfAbsent ensures a
        // duplicate registration can never orphan a live entry/emitter.
        registry.putIfAbsent(traceId, new TraceEntry());
    }

    /**
     * Attach an SSE emitter to an existing trace slot and replay any buffered events.
     * Returns the emitter that the controller should return to the browser.
     *
     * <p>If the trace already finished, the buffered events (including the
     * terminal {@code done}/{@code error} event) are replayed, the emitter is
     * completed and the entry removed. If a stream is already live for this
     * trace, the new attach is rejected and the live stream is left untouched.
     */
    @Override
    public SseEmitter attach(String traceId) {
        maybeSweepExpired();
        TraceEntry entry = registry.get(traceId);
        if (entry == null) {
            // Unknown trace — return a completed emitter with an error event
            SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
            sendEvent(emitter, "error", Map.of("message", "Unknown traceId: " + traceId));
            completeQuietly(emitter);
            return emitter;
        }

        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        boolean completeAfterReplay = false;

        entry.lock.lock();
        try {
            // The entry may have been removed (disconnect cleanup / TTL sweep)
            // between the map lookup and acquiring the lock.
            if (registry.get(traceId) != entry) {
                sendEvent(emitter, "error", Map.of("message", "Unknown traceId: " + traceId));
                completeAfterReplay = true;
                return emitter;
            }

            if (entry.emitter != null) {
                // Duplicate attach: reject the newcomer, keep the live stream.
                sendEvent(emitter, "error",
                        Map.of("message", "Trace already attached: " + traceId));
                completeAfterReplay = true;
                return emitter;
            }

            // Install the emitter and drain the buffer atomically with respect
            // to pushStep/pushDone/pushError (all take the same lock), then
            // replay while still holding the lock so no live event can
            // overtake a buffered one. Sends to a not-yet-returned SseEmitter
            // are queued internally by Spring, so this does not block on the
            // client.
            entry.emitter = emitter;
            registerCleanup(traceId, entry, emitter);

            List<BufferedEvent> replay = new ArrayList<>(entry.buffer);
            entry.buffer.clear();
            for (BufferedEvent buffered : replay) {
                sendEvent(emitter, buffered.eventName(), buffered.payload());
            }

            if (entry.terminal) {
                // Finished before attach: terminal event was part of the
                // replay; now complete and drop the retained entry.
                entry.emitter = null;
                registry.remove(traceId, entry);
                completeAfterReplay = true;
            }
            return emitter;
        } finally {
            entry.lock.unlock();
            if (completeAfterReplay) {
                completeQuietly(emitter);
            }
        }
    }

    /**
     * Push a {@link TraceEvent} (one intercepted method call) to the SSE stream.
     * Buffers the event if the SSE connection has not been established yet.
     * Events arriving after the terminal event are dropped.
     */
    @Override
    public void pushStep(String traceId, TraceEvent event) {
        try {
            TraceEntry entry = registry.get(traceId);
            if (entry == null) return;
            entry.lock.lock();
            try {
                if (entry.terminal) return;
                if (entry.emitter != null) {
                    sendEvent(entry.emitter, "step", event);
                } else if (entry.buffer.size() < MAX_BUFFERED_EVENTS) {
                    entry.buffer.addLast(new BufferedEvent("step", event));
                }
                // else: pre-attach buffer full — drop the step rather
                // than grow without limit; the terminal event still
                // gets through (see pushTerminal).
            } finally {
                entry.lock.unlock();
            }
        } catch (Throwable t) {
            // Tracing failures must never propagate into the advised host method.
            log.warn("Flow SSE: failed to push step for trace {}: {}", traceId, t.toString());
        }
    }

    /**
     * Push the final {@link FlowDoneEvent} and complete the SSE stream.
     * If no browser has attached yet, the event is buffered and the entry is
     * retained for a late attach (see class Javadoc).
     */
    @Override
    public void pushDone(String traceId, FlowDoneEvent event) {
        pushTerminal(traceId, "done", event);
    }

    /**
     * Push an error event and complete the SSE stream.
     * Retained for a late attach exactly like {@link #pushDone}.
     */
    @Override
    public void pushError(String traceId, String message) {
        pushTerminal(traceId, "error",
                Map.of("message", message != null ? message : "Unknown error"));
    }

    /**
     * {@code true} only while a trace is registered and has not reached its
     * terminal event. Lets {@code FlowAspect} ignore arbitrary
     * {@code X-Flow-Trace-Id} headers instead of tracing (and leaking step
     * counters for) traces this registry never issued.
     */
    @Override
    public boolean isTraceActive(String traceId) {
        if (traceId == null) return false;
        TraceEntry entry = registry.get(traceId);
        if (entry == null) return false;
        entry.lock.lock();
        try {
            return !entry.terminal && registry.get(traceId) == entry;
        } finally {
            entry.lock.unlock();
        }
    }

    // ── Internals ─────────────────────────────────────────────────────────────

    private void pushTerminal(String traceId, String eventName, Object payload) {
        maybeSweepExpired();
        SseEmitter toComplete = null;
        try {
            TraceEntry entry = registry.get(traceId);
            if (entry == null) return;
            entry.lock.lock();
            try {
                if (entry.terminal) return; // first terminal event wins
                entry.terminal = true;
                entry.terminalAtMillis = System.currentTimeMillis();
                if (entry.emitter != null) {
                    sendEvent(entry.emitter, eventName, payload);
                    toComplete = entry.emitter;
                    entry.emitter = null;
                    registry.remove(traceId, entry);
                } else {
                    // Nobody attached yet: retain for late attach + replay.
                    // The terminal event always fits: evict oldest steps.
                    while (entry.buffer.size() >= MAX_BUFFERED_EVENTS) {
                        entry.buffer.pollFirst();
                    }
                    entry.buffer.addLast(new BufferedEvent(eventName, payload));
                }
            } finally {
                entry.lock.unlock();
            }
        } catch (Throwable t) {
            log.warn("Flow SSE: failed to push '{}' for trace {}: {}", eventName, traceId, t.toString());
        } finally {
            if (toComplete != null) {
                completeQuietly(toComplete);
            }
        }
    }

    /**
     * Timeout/completion/error cleanup for one specific emitter instance.
     * Identity-checked: a stale emitter's cleanup can never null out or remove
     * an entry that a newer stream is using.
     */
    private void registerCleanup(String traceId, TraceEntry entry, SseEmitter emitter) {
        Runnable cleanup = () -> {
            entry.lock.lock();
            try {
                if (entry.emitter == emitter) {
                    entry.emitter = null;
                    if (!entry.terminal) {
                        // Client went away mid-trace; later pushes become no-ops.
                        registry.remove(traceId, entry);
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
        registry.entrySet().stream()
                .filter(entry -> entry.getValue().terminal)
                .sorted(java.util.Comparator.comparingLong(
                        entry -> entry.getValue().terminalAtMillis))
                .limit(Math.max(1, registry.size() - MAX_TRACKED_TRACES + 1))
                .forEach(entry -> registry.remove(entry.getKey(), entry.getValue()));
    }

    /** Throttled opportunistic eviction of never-attached entries past their TTL. */
    private void maybeSweepExpired() {
        long now = System.currentTimeMillis();
        long last = lastSweepMillis.get();
        if (now - last < SWEEP_INTERVAL_MS) return;
        if (!lastSweepMillis.compareAndSet(last, now)) return;

        for (Map.Entry<String, TraceEntry> mapEntry : registry.entrySet()) {
            TraceEntry entry = mapEntry.getValue();
            if (!entry.lock.tryLock()) continue; // busy entry: retry next sweep
            try {
                if (entry.emitter != null) continue; // live stream: its own timeout cleans up
                boolean expiredCompleted = entry.terminal
                        && now - entry.terminalAtMillis > COMPLETED_RETENTION_MS;
                boolean expiredAbandoned = !entry.terminal
                        && now - entry.createdAtMillis > ABANDONED_TTL_MS;
                if (expiredCompleted || expiredAbandoned) {
                    registry.remove(mapEntry.getKey(), entry);
                }
            } finally {
                entry.lock.unlock();
            }
        }
    }

    private void sendEvent(SseEmitter emitter, String eventName, Object payload) {
        try {
            String json = objectMapper.writeValueAsString(payload);
            emitter.send(SseEmitter.event().name(eventName).data(json));
        } catch (Throwable t) {
            // Covers JsonProcessingException, IOException (client disconnected),
            // IllegalStateException (send to an already-completed emitter) and
            // even StackOverflowError from Jackson recursion. A tracing failure
            // is logged, never thrown into host/executor/controller code.
            log.debug("Flow SSE: failed to send event '{}': {}", eventName, t.toString());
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
        /** Guards emitter, buffer, terminal and terminalAtMillis. */
        final ReentrantLock lock = new ReentrantLock();
        /** Pre-attach events only; drained and cleared on attach. */
        final ArrayDeque<BufferedEvent> buffer = new ArrayDeque<>();
        final long createdAtMillis = System.currentTimeMillis();
        SseEmitter emitter = null;
        boolean terminal = false;
        long terminalAtMillis = 0L;
    }

    private record BufferedEvent(String eventName, Object payload) {}
}
