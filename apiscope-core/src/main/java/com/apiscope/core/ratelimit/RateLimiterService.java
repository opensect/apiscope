package com.apiscope.core.ratelimit;

import com.apiscope.core.config.ApiScopeProperties;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Collections;

/**
 * Per-IP rate limiter using Bucket4j's in-memory token-bucket algorithm.
 * Each IP gets its own bucket (refilled every 60 s). Buckets are stored in a
 * size-bounded map (max 10,000 entries) to prevent unbounded memory growth.
 *
 * <p>When the map is full, requests from previously unseen IPs share a single
 * overflow bucket instead of evicting an existing client's bucket — eviction
 * would hand the evicted client a fresh, full bucket and let a flood of new
 * IPs reset everyone else's limits.</p>
 *
 * <p>For clustered deployments swap with a Bucket4j-Redis proxy.</p>
 *
 * Configured via {@code apiscope.rate-limit.*} in application.properties.
 */
@Service
public class RateLimiterService {

    private static final Logger log = LoggerFactory.getLogger(RateLimiterService.class);
    private static final int MAX_BUCKETS = 10_000;

    private final Map<String, Bucket> buckets = Collections.synchronizedMap(
            new LinkedHashMap<>(64, 0.75f, true));
    private final ApiScopeProperties properties;
    private volatile Bucket overflowBucket;

    public RateLimiterService(ApiScopeProperties properties) {
        this.properties = properties;
    }

    /** Returns {@code true} if the request is allowed, {@code false} if rate limit is exceeded. */
    public boolean tryConsume(String clientIp) {
        ApiScopeProperties.RateLimit config = properties.rateLimit();
        if (!config.enabled()) return true;

        String ip = (clientIp == null || clientIp.isBlank()) ? "unknown" : clientIp;
        Bucket bucket;
        synchronized (buckets) {
            bucket = buckets.get(ip);
            if (bucket == null) {
                if (buckets.size() >= MAX_BUCKETS) {
                    bucket = overflowBucket(config);
                } else {
                    bucket = buildBucket(config);
                    buckets.put(ip, bucket);
                }
            }
        }
        boolean allowed = bucket.tryConsume(1);
        if (!allowed) {
            log.warn("[APIScope] Rate limit exceeded for IP: {} ({} req/min)",
                    ip, config.requestsPerMinute());
        }
        return allowed;
    }

    private Bucket overflowBucket(ApiScopeProperties.RateLimit config) {
        Bucket bucket = overflowBucket;
        if (bucket == null) {
            bucket = buildBucket(config);
            overflowBucket = bucket;
            log.warn("[APIScope] Rate limiter bucket map is full ({} IPs) — new IPs share "
                    + "an overflow bucket until restart.", MAX_BUCKETS);
        }
        return bucket;
    }

    private Bucket buildBucket(ApiScopeProperties.RateLimit config) {
        Bandwidth limit = Bandwidth.builder()
                .capacity(config.requestsPerMinute())
                .refillGreedy(config.requestsPerMinute(), Duration.ofMinutes(1))
                .build();
        return Bucket.builder().addLimit(limit).build();
    }
}
