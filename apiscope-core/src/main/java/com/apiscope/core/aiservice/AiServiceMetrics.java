package com.apiscope.core.aiservice;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/** Bounded in-memory counters for Java-to-AI-service calls. */
final class AiServiceMetrics {

    private final AtomicLong requests = new AtomicLong();
    private final AtomicLong errors = new AtomicLong();
    private final AtomicLong totalLatencyMillis = new AtomicLong();
    private final AtomicLong maxLatencyMillis = new AtomicLong();
    private final AtomicLong bulkheadRejections = new AtomicLong();
    private final AtomicLong circuitBreakerRejections = new AtomicLong();
    private final AtomicLong retries = new AtomicLong();

    void record(long latencyMillis, boolean error) {
        requests.incrementAndGet();
        if (error) errors.incrementAndGet();
        totalLatencyMillis.addAndGet(Math.max(0, latencyMillis));
        maxLatencyMillis.accumulateAndGet(Math.max(0, latencyMillis),
                Math::max);
    }

    void bulkheadRejected() { bulkheadRejections.incrementAndGet(); }
    void circuitBreakerRejected() { circuitBreakerRejections.incrementAndGet(); }
    void retried() { retries.incrementAndGet(); }

    Map<String, Object> snapshot(AiCircuitBreaker breaker) {
        long count = requests.get();
        return Map.of(
                "requests", count,
                "errors", errors.get(),
                "averageLatencyMillis",
                count == 0 ? 0 : totalLatencyMillis.get() / count,
                "maxLatencyMillis", maxLatencyMillis.get(),
                "bulkheadRejections", bulkheadRejections.get(),
                "circuitBreakerRejections", circuitBreakerRejections.get(),
                "retries", retries.get(),
                "circuitBreakerState",
                breaker.state().name().toLowerCase(),
                "consecutiveFailures", breaker.consecutiveFailures());
    }
}
