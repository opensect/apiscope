package com.apiscope.flow.tracing;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Bounded in-memory span store: at most {@code maxSpans} spans are kept,
 * oldest evicted first. This is a developer-tool buffer, not a tracing
 * backend — spans are lost on restart and old traces age out.
 *
 * <p>Spans are indexed by trace id (H3/M5): {@link #byTraceId},
 * {@link #hasTrace} and {@link #hasSpan} touch only that trace's spans,
 * never an O(n) scan of the whole store under the lock. Reads copy span
 * references under the lock and sort outside it. The hard cap is
 * {@link #HARD_MAX_SPANS} whatever the property says, so a misconfigured
 * {@code max-spans} cannot turn the buffer into a memory hazard, and
 * internal spans per trace are capped ({@link #MAX_INTERNAL_PER_TRACE})
 * so one method-heavy trace cannot evict everything else. Spans without
 * a usable trace/span id are rejected on add.</p>
 */
public class SpanStore {

    /** Absolute retention ceiling, independent of configuration. */
    static final int HARD_MAX_SPANS = 100_000;

    /** Max internal (method) spans retained for a single trace (M4). */
    static final int MAX_INTERNAL_PER_TRACE = 1_000;

    private final int maxSpans;
    private final ReentrantLock lock = new ReentrantLock();
    /** All retained spans, oldest first (eviction order). */
    private final Deque<Span> spans = new java.util.concurrent.ConcurrentLinkedDeque<>();
    /** Trace-id index: that trace's retained spans, insertion order. */
    private final Map<String, Deque<Span>> byTrace =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** Internal-span count per trace, for the per-trace cap. */
    private final Map<String, Integer> internalCounts =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicInteger spanCount =
            new java.util.concurrent.atomic.AtomicInteger();

    public SpanStore(int maxSpans) {
        this.maxSpans = Math.max(100, Math.min(HARD_MAX_SPANS, maxSpans));
    }

    public void add(Span span) {
        if (span == null || span.traceId() == null || span.traceId().isBlank()
                || span.spanId() == null || span.spanId().isBlank()) {
            return;
        }
        lock.lock();
        try {
            if ("internal".equals(span.kind())
                    && internalCounts.getOrDefault(span.traceId(), 0)
                            >= MAX_INTERNAL_PER_TRACE) {
                return; // per-trace internal cap; server/client/db still land
            }
            spans.addLast(span);
            spanCount.incrementAndGet();
            byTrace.computeIfAbsent(span.traceId(),
                    id -> new java.util.concurrent.ConcurrentLinkedDeque<>())
                    .addLast(span);
            if ("internal".equals(span.kind())) {
                internalCounts.merge(span.traceId(), 1, Integer::sum);
            }
            while (spanCount.get() > maxSpans) {
                evictOldest();
            }
        } finally {
            lock.unlock();
        }
    }

    private void evictOldest() {
        Span oldest = spans.pollFirst();
        if (oldest == null) return;
        spanCount.decrementAndGet();
        Deque<Span> traceSpans = byTrace.get(oldest.traceId());
        if (traceSpans != null) {
            // The oldest span overall is also the oldest of its trace.
            if (traceSpans.peekFirst() == oldest) {
                traceSpans.pollFirst();
            } else {
                traceSpans.remove(oldest);
            }
            if (traceSpans.isEmpty()) {
                byTrace.remove(oldest.traceId());
            }
        }
        if ("internal".equals(oldest.kind())) {
            internalCounts.computeIfPresent(oldest.traceId(),
                    (id, count) -> count <= 1 ? null : count - 1);
        }
    }

    /** Local spans for one trace, sorted by start time. */
    public List<Span> byTraceId(String traceId) {
        if (traceId == null) return List.of();
        // Weakly-consistent copy outside the lock (M5).
        Deque<Span> traceSpans = byTrace.get(traceId);
        List<Span> result = traceSpans == null
                ? new ArrayList<>() : new ArrayList<>(traceSpans);
        result.sort(Comparator.comparingLong(Span::startEpochMs));
        return List.copyOf(result);
    }

    /** Copy of every retained span, oldest first; safe to aggregate over. */
    public List<Span> snapshot() {
        // Weakly-consistent copy outside the lock (M5): recording is
        // never blocked by a topology read copying the whole store.
        return List.copyOf(spans);
    }

    /** Whether any retained span belongs to this trace. */
    public boolean hasTrace(String traceId) {
        if (traceId == null) return false;
        Deque<Span> traceSpans = byTrace.get(traceId);
        return traceSpans != null && !traceSpans.isEmpty();
    }

    /** Whether this exact span is retained (a known parent). */
    public boolean hasSpan(String traceId, String spanId) {
        if (traceId == null || spanId == null) return false;
        Deque<Span> traceSpans = byTrace.get(traceId);
        if (traceSpans == null) return false;
        for (Span span : traceSpans) {
            if (spanId.equals(span.spanId())) return true;
        }
        return false;
    }

    /** Retained span count for one trace (0 when unknown). */
    public int traceSpanCount(String traceId) {
        if (traceId == null) return 0;
        Deque<Span> traceSpans = byTrace.get(traceId);
        return traceSpans == null ? 0 : traceSpans.size();
    }

    public int size() {
        return spanCount.get();
    }
}
