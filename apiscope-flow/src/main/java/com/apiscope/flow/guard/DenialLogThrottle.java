package com.apiscope.flow.guard;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Throttles guard-denial warnings to one per minute (with a
 * suppressed count), the same pattern as the core rate limiter's
 * rejection logging: a flood of denied callers must not flood the
 * log either. The denial itself is never throttled — only its log
 * line. (Duplicated from the core module: flow has no core
 * dependency, exactly like the guards themselves.)
 */
final class DenialLogThrottle {

    private static final long LOG_THROTTLE_MS =
            Duration.ofMinutes(1).toMillis();

    private final LongSupplier clockMs;
    private final AtomicLong lastLogMs = new AtomicLong(Long.MIN_VALUE);
    private final AtomicLong suppressed = new AtomicLong();

    DenialLogThrottle() {
        this(System::currentTimeMillis);
    }

    /** Seam for tests: a controllable clock. */
    DenialLogThrottle(LongSupplier clockMs) {
        this.clockMs = clockMs == null
                ? System::currentTimeMillis : clockMs;
    }

    /**
     * Whether this denial may be logged now. Returns the number of
     * denials suppressed since the last logged one (0 or more) when
     * logging is allowed, or -1 when this denial's log line is
     * suppressed.
     */
    long acquire() {
        while (true) {
            long last = lastLogMs.get();
            long now = clockMs.getAsLong();
            if (last != Long.MIN_VALUE && now - last < LOG_THROTTLE_MS) {
                suppressed.incrementAndGet();
                return -1;
            }
            if (lastLogMs.compareAndSet(last, now)) {
                return suppressed.getAndSet(0);
            }
        }
    }

    /** Log-message suffix naming suppressed denials, or empty. */
    static String suppressedSuffix(long suppressedCount) {
        return suppressedCount > 0
                ? " (" + suppressedCount + " similar denial(s) not "
                        + "logged in the last minute.)"
                : "";
    }
}
