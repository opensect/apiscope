package com.apiscope.core.aiservice;

import com.apiscope.core.config.ApiScopeProperties;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Small circuit breaker for Java-to-AI-service calls. Closed normally;
 * opens after consecutive transport failures so a down service fails
 * fast instead of tying up request threads; after the open interval a
 * single half-open probe decides whether to close again. HTTP answers
 * from the service (even provider errors) count as reachable.
 */
final class AiCircuitBreaker {

    enum State { CLOSED, OPEN, HALF_OPEN }

    /**
     * What a caller was admitted as. A {@code PROBE} caller owns the
     * single half-open slot and must always settle it — reachable,
     * transport failure, or abandoned (bulkhead rejection, client
     * cancel) — or the breaker wedges half-open forever.
     */
    enum Permit { NORMAL, PROBE }

    private final ApiScopeProperties.AiService.Resilience settings;
    private final Clock clock;
    private final AtomicInteger consecutiveFailures = new AtomicInteger();
    private final AtomicReference<Instant> openUntil =
            new AtomicReference<>(Instant.EPOCH);
    private final AtomicReference<Boolean> probeInFlight =
            new AtomicReference<>(false);

    AiCircuitBreaker(ApiScopeProperties.AiService.Resilience settings) {
        this(settings, Clock.systemUTC());
    }

    AiCircuitBreaker(ApiScopeProperties.AiService.Resilience settings,
                     Clock clock) {
        this.settings = settings;
        this.clock = clock;
    }

    boolean tryAcquire() {
        return tryAcquirePermit() != null;
    }

    /** Admission permit, or null when the breaker rejects the call. */
    synchronized Permit tryAcquirePermit() {
        if (!settings.circuitBreakerEnabled()) return Permit.NORMAL;
        Instant until = openUntil.get();
        if (until.isAfter(clock.instant())) return null;
        if (consecutiveFailures.get()
                >= settings.circuitBreakerFailureThreshold()) {
            // Half-open: exactly one probe at a time.
            return probeInFlight.compareAndSet(false, true)
                    ? Permit.PROBE : null;
        }
        return Permit.NORMAL;
    }

    /**
     * The admitted call never reached the service (bulkhead full,
     * client cancelled): release the probe slot without counting a
     * failure, so the next call can probe. A normal permit never
     * clears another call's probe.
     */
    synchronized void onAbandoned(Permit permit) {
        if (permit == Permit.PROBE) probeInFlight.set(false);
    }

    /**
     * The service answered. Only the probe itself may settle a
     * half-open breaker: a stale {@code NORMAL} call admitted before
     * the breaker opened, answering while the probe is in flight,
     * must neither close the breaker nor clear the probe slot — the
     * probe's own result decides. With no probe in flight a normal
     * success resets the failure count as before.
     */
    synchronized void onReachable(Permit permit) {
        if (permit != Permit.PROBE && probeInFlight.get()) return;
        consecutiveFailures.set(0);
        openUntil.set(Instant.EPOCH);
        if (permit == Permit.PROBE) probeInFlight.set(false);
    }

    /**
     * Transport failure. As with {@link #onReachable(Permit)}, a stale
     * {@code NORMAL} failure must not settle (or re-open over) a
     * half-open probe already in flight; the probe decides. A probe
     * failure re-opens the breaker for another interval.
     */
    synchronized void onTransportFailure(Permit permit) {
        if (permit != Permit.PROBE && probeInFlight.get()) return;
        if (permit == Permit.PROBE) probeInFlight.set(false);
        if (!settings.circuitBreakerEnabled()) return;
        int failures = consecutiveFailures.incrementAndGet();
        if (failures >= settings.circuitBreakerFailureThreshold()) {
            openUntil.set(clock.instant().plus(Duration.ofSeconds(
                    settings.circuitBreakerOpenSeconds())));
        }
    }

    State state() {
        if (!settings.circuitBreakerEnabled()) return State.CLOSED;
        if (openUntil.get().isAfter(clock.instant())) return State.OPEN;
        return consecutiveFailures.get()
                >= settings.circuitBreakerFailureThreshold()
                ? State.HALF_OPEN : State.CLOSED;
    }

    int consecutiveFailures() {
        return consecutiveFailures.get();
    }
}
