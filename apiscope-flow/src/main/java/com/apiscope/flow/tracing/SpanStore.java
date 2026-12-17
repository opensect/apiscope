package com.apiscope.flow.tracing;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;

/**
 * Bounded in-memory span store: at most {@code maxSpans} spans are kept,
 * oldest evicted first. This is a developer-tool buffer, not a tracing
 * backend — spans are lost on restart and old traces age out.
 *
 * <p>Reads copy span references under the lock and sort outside it, so a
 * topology/trace read never blocks span recording for longer than the
 * copy. Spans without a usable trace/span id are rejected on add: a
 * null trace id would otherwise poison every later {@link #byTraceId}
 * lookup.</p>
 */
public class SpanStore {

    private final int maxSpans;
    private final Deque<Span> spans = new ArrayDeque<>();

    public SpanStore(int maxSpans) {
        this.maxSpans = Math.max(100,
                Math.min(TracingProperties.MAX_SPANS_LIMIT, maxSpans));
    }

    public synchronized void add(Span span) {
        if (span == null || span.traceId() == null || span.traceId().isBlank()
                || span.spanId() == null || span.spanId().isBlank()) {
            return;
        }
        spans.addLast(span);
        while (spans.size() > maxSpans) {
            spans.pollFirst();
        }
    }

    /** Local spans for one trace, sorted by start time. */
    public List<Span> byTraceId(String traceId) {
        if (traceId == null) return List.of();
        List<Span> result = new ArrayList<>();
        synchronized (this) {
            for (Span span : spans) {
                if (traceId.equals(span.traceId())) result.add(span);
            }
        }
        result.sort(Comparator.comparingLong(Span::startEpochMs));
        return List.copyOf(result);
    }

    /** Copy of every retained span, oldest first; safe to aggregate over. */
    public synchronized List<Span> snapshot() {
        return List.copyOf(spans);
    }

    /** Whether any retained span belongs to this trace. */
    public synchronized boolean hasTrace(String traceId) {
        if (traceId == null) return false;
        for (Span span : spans) {
            if (traceId.equals(span.traceId())) return true;
        }
        return false;
    }

    /** Whether this exact span is retained (a known parent). */
    public synchronized boolean hasSpan(String traceId, String spanId) {
        if (traceId == null || spanId == null) return false;
        for (Span span : spans) {
            if (traceId.equals(span.traceId()) && spanId.equals(span.spanId())) {
                return true;
            }
        }
        return false;
    }

    public synchronized int size() {
        return spans.size();
    }
}
