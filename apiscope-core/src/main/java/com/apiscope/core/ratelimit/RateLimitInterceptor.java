package com.apiscope.core.ratelimit;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * MVC interceptor that enforces per-IP rate limiting before any controller is invoked.
 * Registered by {@link com.apiscope.core.config.ApiScopeMvcConfigurer}.
 *
 * <p>The client IP is the socket remote address. {@code X-Forwarded-For} is
 * honoured only when the remote address is a configured trusted proxy
 * ({@code apiscope.rate-limit.trusted-proxies}); otherwise any client could
 * spoof the header to obtain a fresh rate-limit bucket per request.</p>
 */
public class RateLimitInterceptor implements HandlerInterceptor {

    private final RateLimiterService rateLimiterService;
    private final Set<String> trustedProxies;

    public RateLimitInterceptor(RateLimiterService rateLimiterService) {
        this(rateLimiterService, List.of());
    }

    public RateLimitInterceptor(RateLimiterService rateLimiterService, List<String> trustedProxies) {
        this.rateLimiterService = rateLimiterService;
        this.trustedProxies = trustedProxies == null ? Set.of()
                : trustedProxies.stream()
                        .filter(Objects::nonNull)
                        .map(String::strip)
                        .filter(proxy -> !proxy.isEmpty())
                        .collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public boolean preHandle(HttpServletRequest request,
                             HttpServletResponse response,
                             Object handler) throws Exception {
        String ip = extractClientIp(request);
        if (!rateLimiterService.tryConsume(ip)) {
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write("{\"error\":\"Rate limit exceeded. Please slow down.\"," + "\"answer\":\"Rate limit exceeded. Please slow down.\"}");
            return false;
        }
        return true;
    }

    /**
     * Resolves the client IP. The {@code X-Forwarded-For} chain is walked
     * from the right (closest hop first), skipping trusted proxies; the first
     * untrusted address is the client. If the immediate peer is not a trusted
     * proxy, the header is ignored entirely.
     */
    private String extractClientIp(HttpServletRequest request) {
        String remoteAddr = request.getRemoteAddr();
        if (remoteAddr == null || remoteAddr.isBlank()) return "unknown";
        if (!trustedProxies.contains(remoteAddr)) return remoteAddr;

        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded == null || forwarded.isBlank()) return remoteAddr;

        List<String> chain = new ArrayList<>();
        for (String hop : forwarded.split(",")) {
            String trimmed = hop.strip();
            if (!trimmed.isEmpty()) chain.add(trimmed);
        }
        chain.add(remoteAddr);

        int index = chain.size() - 1;
        while (index > 0 && trustedProxies.contains(chain.get(index))) {
            index--;
        }
        return chain.get(index);
    }
}
