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
 */
public class SpanStore {

    private final int maxSpans;
    private final Deque<Span> spans = new ArrayDeque<>();

    public SpanStore(int maxSpans) {
        this.maxSpans = Math.max(100, maxSpans);
    }

    public synchronized void add(Span span) {
        if (span == null) return;
        spans.addLast(span);
        while (spans.size() > maxSpans) {
            spans.pollFirst();
        }
    }

    /** Local spans for one trace, sorted by start time. */
    public synchronized List<Span> byTraceId(String traceId) {
        List<Span> result = new ArrayList<>();
        for (Span span : spans) {
            if (span.traceId().equals(traceId)) result.add(span);
        }
        result.sort(Comparator.comparingLong(Span::startEpochMs));
        return List.copyOf(result);
    }

    /** Copy of every retained span, oldest first; safe to aggregate over. */
    public synchronized List<Span> snapshot() {
        return List.copyOf(spans);
    }

    public synchronized int size() {
        return spans.size();
    }
}
