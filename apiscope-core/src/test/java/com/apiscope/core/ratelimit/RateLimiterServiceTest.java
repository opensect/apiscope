package com.apiscope.core.ratelimit;

import com.apiscope.core.config.ApiScopeProperties;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Rate-limiter behaviour beyond the interceptor basics: per-IP isolation,
 * disabled mode, exact capacity boundary, overflow sharing, and the
 * trusted-proxy X-Forwarded-For chain walk.
 */
class RateLimiterServiceTest {

    private static ApiScopeProperties properties(boolean enabled, int perMinute) {
        return new ApiScopeProperties(true, 5, null, "./store.json",
                new ApiScopeProperties.RateLimit(enabled, perMinute, List.of()),
                new ApiScopeProperties.Cors(List.of()), null);
    }

    @Test
    @DisplayName("each IP has its own budget; exhausting one does not block another")
    void perIpIsolation() {
        RateLimiterService limiter = new RateLimiterService(properties(true, 2));

        assertThat(limiter.tryConsume("10.0.0.1")).isTrue();
        assertThat(limiter.tryConsume("10.0.0.1")).isTrue();
        assertThat(limiter.tryConsume("10.0.0.1")).isFalse();
        assertThat(limiter.tryConsume("10.0.0.2")).isTrue();
    }

    @Test
    @DisplayName("capacity boundary is exact: N allowed, N+1 rejected")
    void exactCapacityBoundary() {
        RateLimiterService limiter = new RateLimiterService(properties(true, 3));
        assertThat(limiter.tryConsume("10.0.0.9")).isTrue();
        assertThat(limiter.tryConsume("10.0.0.9")).isTrue();
        assertThat(limiter.tryConsume("10.0.0.9")).isTrue();
        assertThat(limiter.tryConsume("10.0.0.9")).isFalse();
    }

    @Test
    @DisplayName("disabled rate limiting allows everything")
    void disabled_allowsAll() {
        RateLimiterService limiter = new RateLimiterService(properties(false, 1));
        for (int i = 0; i < 50; i++) {
            assertThat(limiter.tryConsume("10.0.0.1")).isTrue();
        }
    }

    @Test
    @DisplayName("null and blank IPs share the single unknown bucket")
    void blankIp_sharesUnknownBucket() {
        RateLimiterService limiter = new RateLimiterService(properties(true, 1));
        assertThat(limiter.tryConsume(null)).isTrue();
        assertThat(limiter.tryConsume("  ")).isFalse();
        assertThat(limiter.tryConsume("10.0.0.1")).isTrue();
    }

    @Test
    @DisplayName("trusted proxy chain: first untrusted hop from the right is the client")
    void trustedProxyChainWalk() throws Exception {
        RateLimiterService limiter = new RateLimiterService(properties(true, 1));
        RateLimitInterceptor interceptor = new RateLimitInterceptor(
                limiter, List.of("10.0.0.254", "10.0.0.253"));

        // Client 203.0.113.7 -> proxy .253 -> proxy .254 (immediate peer).
        assertThat(preHandle(interceptor, "10.0.0.254",
                "203.0.113.7, 10.0.0.253")).isTrue();
        // Same client again: budget exhausted even though header is identical.
        assertThat(preHandle(interceptor, "10.0.0.254",
                "203.0.113.7, 10.0.0.253")).isFalse();
        // A spoofed extra leftmost hop does not mint a fresh bucket: the
        // walk still lands on 203.0.113.7.
        assertThat(preHandle(interceptor, "10.0.0.254",
                "198.51.100.99, 203.0.113.7, 10.0.0.253")).isFalse();
        // A different real client behind the same proxies is unaffected.
        assertThat(preHandle(interceptor, "10.0.0.254",
                "203.0.113.8, 10.0.0.253")).isTrue();
    }

    @Test
    @DisplayName("trusted peer without X-Forwarded-For is rate-limited as itself")
    void trustedPeerWithoutHeader() throws Exception {
        RateLimiterService limiter = new RateLimiterService(properties(true, 1));
        RateLimitInterceptor interceptor =
                new RateLimitInterceptor(limiter, List.of("10.0.0.254"));

        assertThat(preHandle(interceptor, "10.0.0.254", null)).isTrue();
        assertThat(preHandle(interceptor, "10.0.0.254", null)).isFalse();
    }

    private static boolean preHandle(RateLimitInterceptor interceptor,
                                     String remoteAddr, String forwardedFor)
            throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(remoteAddr);
        if (forwardedFor != null) request.addHeader("X-Forwarded-For", forwardedFor);
        HttpServletResponse response = new MockHttpServletResponse();
        return interceptor.preHandle(request, response, new Object());
    }
}
