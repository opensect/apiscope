package com.apiscope.core.ratelimit;

import com.apiscope.core.config.ApiScopeProperties;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Per-IP rate limiter using Bucket4j's in-memory token-bucket algorithm.
 * Each IP gets its own bucket (refilled every 60 s). Buckets are stored in a
 * size-bounded map (max 10,000 entries) to prevent unbounded memory growth.
 *
 * <p>Idle buckets expire: a bucket untouched for a full refill period is
 * back to full, so evicting it is indistinguishable from keeping it — the
 * client simply gets a fresh full bucket next time, exactly what the
 * refill would have given it. Eviction runs when a new IP arrives at a
 * full map, so the overflow bucket is a temporary state under a flood,
 * not a permanent one. A bucket that is not yet full is never evicted:
 * that would hand its owner a fresh allowance.</p>
 *
 * <p>Rejection logging is throttled to one warning per minute (with a
 * suppressed count), so a flood cannot flood the log either.</p>
 *
 * <p>For clustered deployments swap with a Bucket4j-Redis proxy.</p>
 *
 * Configured via {@code apiscope.rate-limit.*} in application.properties.
 */
@Service
public class RateLimiterService {

    private static final Logger log = LoggerFactory.getLogger(RateLimiterService.class);
    static final int MAX_BUCKETS = 10_000;
    /** Entries examined per eviction pass; never a full-map scan. */
    static final int EVICTION_SCAN_LIMIT = 256;
    /** Longest accepted bucket key (an IPv6 literal fits easily). */
    static final int MAX_KEY_LENGTH = 64;
    /** Refill period; also the idle time after which a bucket is full again. */
    private static final long REFILL_PERIOD_MS = Duration.ofMinutes(1).toMillis();
    private static final long LOG_THROTTLE_MS = Duration.ofMinutes(1).toMillis();

    private record Entry(Bucket bucket, long lastSeenMs) {}

    private final Map<String, Entry> buckets =
            new LinkedHashMap<>(64, 0.75f, true);
    private final ApiScopeProperties properties;
    private final int maxBuckets;
    private final LongSupplier clockMs;
    private volatile Bucket overflowBucket;
    private final AtomicLong lastRejectionLogMs = new AtomicLong(Long.MIN_VALUE);
    private final AtomicLong suppressedRejectionLogs = new AtomicLong();

    // @Autowired: with the package-private test-seam constructor below,
    // Spring cannot infer which constructor to use and would look for a
    // (nonexistent) default constructor, failing host startup.
    @Autowired
    public RateLimiterService(ApiScopeProperties properties) {
        this(properties, properties.rateLimit().maxBuckets(),
                System::currentTimeMillis);
    }

    /** Seam for tests: smaller cap and a controllable clock. */
    RateLimiterService(ApiScopeProperties properties, int maxBuckets,
                       LongSupplier clockMs) {
        this.properties = properties;
        this.maxBuckets = maxBuckets > 0 ? maxBuckets : MAX_BUCKETS;
        this.clockMs = clockMs == null ? System::currentTimeMillis : clockMs;
    }

    /** Returns {@code true} if the request is allowed, {@code false} if rate limit is exceeded. */
    public boolean tryConsume(String clientIp) {
        ApiScopeProperties.RateLimit config = properties.rateLimit();
        if (!config.enabled()) return true;

        String ip = normaliseKey(clientIp);
        long now = clockMs.getAsLong();
        Bucket bucket;
        synchronized (buckets) {
            Entry entry = buckets.get(ip);
            if (entry != null) {
                bucket = entry.bucket();
                buckets.put(ip, new Entry(bucket, now));
            } else {
                if (buckets.size() >= maxBuckets) {
                    evictIdleBuckets(now);
                }
                if (buckets.size() >= maxBuckets) {
                    bucket = overflowBucket(config);
                } else {
                    bucket = buildBucket(config);
                    buckets.put(ip, new Entry(bucket, now));
                }
            }
        }
        boolean allowed = bucket.tryConsume(1);
        if (!allowed) logRejection(ip, config, now);
        return allowed;
    }

    /**
     * Seconds until this IP's bucket has a token again (for the
     * {@code Retry-After} header); at least 1 when limited, 0 when a
     * token is already available or the limiter is disabled.
     */
    public long retryAfterSeconds(String clientIp) {
        ApiScopeProperties.RateLimit config = properties.rateLimit();
        if (!config.enabled()) return 0;
        String ip = normaliseKey(clientIp);
        Bucket bucket;
        synchronized (buckets) {
            Entry entry = buckets.get(ip);
            bucket = entry != null ? entry.bucket() : overflowBucket;
        }
        if (bucket == null) return 0;
        long nanos = bucket.estimateAbilityToConsume(1)
                .getNanosToWaitForRefill();
        if (nanos <= 0) return 0;
        return Math.max(1, (nanos + 999_999_999L) / 1_000_000_000L);
    }

    /** Number of tracked per-IP buckets (tests/diagnostics). */
    int bucketCount() {
        synchronized (buckets) {
            return buckets.size();
        }
    }

    /**
     * Removes buckets idle for at least one refill period: greedy refill
     * guarantees such a bucket is back to capacity, so evicting it gives
     * its owner nothing they would not already have. Caller holds the
     * buckets lock.
     *
     * <p>The map is access-ordered (least recently seen first), so
     * idle buckets cluster at the head: scan from there, stop at the
     * first still-active bucket, and never examine more than
     * {@link #EVICTION_SCAN_LIMIT} entries — eviction is not an O(n)
     * scan under the lock on every new IP during a flood.</p>
     */
    private void evictIdleBuckets(long now) {
        var iterator = buckets.values().iterator();
        int scanned = 0;
        while (iterator.hasNext() && scanned < EVICTION_SCAN_LIMIT) {
            Entry entry = iterator.next();
            scanned++;
            if (now - entry.lastSeenMs() >= REFILL_PERIOD_MS) {
                iterator.remove();
            } else {
                break;
            }
        }
    }

    /**
     * Bucket keys are IP literals only: anything else (oversized,
     * control characters, hostnames, header junk) shares the single
     * {@code unknown} bucket instead of minting unbounded keys or
     * polluting logs.
     */
    static String normaliseKey(String clientIp) {
        if (clientIp == null) return "unknown";
        String ip = clientIp.strip();
        if (ip.isEmpty() || ip.length() > MAX_KEY_LENGTH) return "unknown";
        for (int i = 0; i < ip.length(); i++) {
            char c = ip.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')
                    || (c >= 'A' && c <= 'F') || c == '.' || c == ':';
            if (!ok) return "unknown";
        }
        return ip;
    }

    private void logRejection(String ip, ApiScopeProperties.RateLimit config,
                              long now) {
        long last = lastRejectionLogMs.get();
        if (now - last < LOG_THROTTLE_MS
                || !lastRejectionLogMs.compareAndSet(last, now)) {
            suppressedRejectionLogs.incrementAndGet();
            return;
        }
        long suppressed = suppressedRejectionLogs.getAndSet(0);
        if (suppressed > 0) {
            log.warn("[APIScope] Rate limit exceeded for IP: {} ({} req/min); "
                    + "{} similar rejection(s) not logged in the last minute.",
                    ip, config.requestsPerMinute(), suppressed);
        } else {
            log.warn("[APIScope] Rate limit exceeded for IP: {} ({} req/min)",
                    ip, config.requestsPerMinute());
        }
    }

    private Bucket overflowBucket(ApiScopeProperties.RateLimit config) {
        Bucket bucket = overflowBucket;
        if (bucket == null) {
            bucket = buildBucket(config);
            overflowBucket = bucket;
            log.warn("[APIScope] Rate limiter bucket map is full ({} IPs) — new IPs "
                    + "share an overflow bucket until idle buckets expire.",
                    maxBuckets);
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
