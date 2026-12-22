package com.apiscope.core.security;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/** Denial warnings: first logs, a minute of flood is counted. */
class DenialLogThrottleTest {

    @Test
    void oneLogPerMinuteWithSuppressedCount() {
        AtomicLong now = new AtomicLong(1_000_000L);
        var throttle = new DenialLogThrottle(now::get);
        assertThat(throttle.acquire()).isZero();
        assertThat(throttle.acquire()).isEqualTo(-1);
        assertThat(throttle.acquire()).isEqualTo(-1);
        now.addAndGet(59_000);
        assertThat(throttle.acquire()).isEqualTo(-1);
        now.addAndGet(1_000);
        assertThat(throttle.acquire()).isEqualTo(3);
        assertThat(throttle.acquire()).isEqualTo(-1);
        assertThat(DenialLogThrottle.suppressedSuffix(0)).isEmpty();
        assertThat(DenialLogThrottle.suppressedSuffix(3))
                .contains("3 similar denial(s)");
    }
}
