package com.apiscope.core.ratelimit;

import com.apiscope.core.security.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.List;

/**
 * MVC interceptor that enforces per-IP rate limiting before any controller is invoked.
 * Registered by {@link com.apiscope.core.config.ApiScopeMvcConfigurer}.
 *
 * <p>The client IP is resolved by {@link ClientIpResolver} (shared with the
 * default-protection check): the socket remote address, with
 * {@code X-Forwarded-For} honoured only from a configured trusted proxy
 * ({@code apiscope.rate-limit.trusted-proxies}); otherwise any client could
 * spoof the header to obtain a fresh rate-limit bucket per request.</p>
 */
public class RateLimitInterceptor implements HandlerInterceptor {

    private final RateLimiterService rateLimiterService;
    private final ClientIpResolver clientIpResolver;

    public RateLimitInterceptor(RateLimiterService rateLimiterService) {
        this(rateLimiterService, List.of());
    }

    public RateLimitInterceptor(RateLimiterService rateLimiterService, List<String> trustedProxies) {
        this.rateLimiterService = rateLimiterService;
        this.clientIpResolver = new ClientIpResolver(trustedProxies);
    }

    @Override
    public boolean preHandle(HttpServletRequest request,
                             HttpServletResponse response,
                             Object handler) throws Exception {
        String ip = extractClientIp(request);
        if (!rateLimiterService.tryConsume(ip)) {
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            long retryAfter = rateLimiterService.retryAfterSeconds(ip);
            if (retryAfter > 0) {
                response.setHeader("Retry-After", Long.toString(retryAfter));
            }
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write("{\"error\":\"Rate limit exceeded. Please slow down.\","
                    + "\"kind\":\"rate-limited\","
                    + "\"answer\":\"Rate limit exceeded. Please slow down.\"}");
            return false;
        }
        return true;
    }

    /** Resolved client IP; {@code "unknown"} when none is usable. */
    private String extractClientIp(HttpServletRequest request) {
        return clientIpResolver.resolve(request).orElse("unknown");
    }
}
