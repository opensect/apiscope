package com.apiscope.core.ratelimit;

import com.apiscope.core.config.ApiScopeProperties;
import com.apiscope.core.security.ClientIpResolver;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Audit hardening: bucket-key validation, idle eviction, and strict
 * client-IP resolution.
 */
class RateLimitHardeningTest {

    private static ApiScopeProperties properties(int requestsPerMinute) {
        return new ApiScopeProperties(true,
                new ApiScopeProperties.RateLimit(true, requestsPerMinute,
                        List.of()),
                new ApiScopeProperties.Cors(List.of()), null);
    }

    @Test
    void junkKeysShareUnknownBucket() {
        assertThat(RateLimiterService.normaliseKey(null))
                .isEqualTo("unknown");
        assertThat(RateLimiterService.normaliseKey("evil\nhost"))
                .isEqualTo("unknown");
        assertThat(RateLimiterService.normaliseKey("x".repeat(500)))
                .isEqualTo("unknown");
        assertThat(RateLimiterService.normaliseKey("203.0.113.7"))
                .isEqualTo("203.0.113.7");
        assertThat(RateLimiterService.normaliseKey("2001:db8::1"))
                .isEqualTo("2001:db8::1");

        var limiter = new RateLimiterService(properties(1), 100,
                System::currentTimeMillis);
        assertThat(limiter.tryConsume("junk-one")).isTrue();
        // Different junk, same unknown bucket: already exhausted.
        assertThat(limiter.tryConsume("junk-two")).isFalse();
        assertThat(limiter.bucketCount()).isEqualTo(1);
    }

    @Test
    void idleBucketsEvictWhenFull() {
        AtomicLong clock = new AtomicLong(0);
        var limiter = new RateLimiterService(properties(100), 2,
                clock::get);
        assertThat(limiter.tryConsume("10.0.0.1")).isTrue();
        assertThat(limiter.tryConsume("10.0.0.2")).isTrue();
        assertThat(limiter.bucketCount()).isEqualTo(2);
        // Both idle past a refill period: a new IP evicts them
        // instead of landing in the shared overflow bucket.
        clock.set(61_000);
        assertThat(limiter.tryConsume("10.0.0.3")).isTrue();
        assertThat(limiter.bucketCount()).isEqualTo(1);
    }

    @Test
    void resolverRejectsNonLiteralAndOversizedForwardedFor() {
        var resolver = new ClientIpResolver(List.of("10.0.0.1"));

        var hostname = new MockHttpServletRequest();
        hostname.setRemoteAddr("some-host.internal");
        assertThat(resolver.resolve(hostname)).isEmpty();
        assertThat(resolver.isLoopbackClient(hostname)).isFalse();

        var oversized = new MockHttpServletRequest();
        oversized.setRemoteAddr("10.0.0.1");
        oversized.addHeader("X-Forwarded-For", "1.2.3.4, ".repeat(1000));
        assertThat(resolver.resolve(oversized)).isEmpty();

        var junkHop = new MockHttpServletRequest();
        junkHop.setRemoteAddr("10.0.0.1");
        junkHop.addHeader("X-Forwarded-For", "not-an-ip");
        assertThat(resolver.resolve(junkHop)).isEmpty();

        var good = new MockHttpServletRequest();
        good.setRemoteAddr("10.0.0.1");
        good.addHeader("X-Forwarded-For", "203.0.113.9");
        assertThat(resolver.resolve(good)).contains("203.0.113.9");
    }
}
