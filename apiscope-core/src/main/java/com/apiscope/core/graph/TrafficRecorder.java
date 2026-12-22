package com.apiscope.core.graph;

import java.util.ArrayList;
import java.util.LinkedList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bounded in-memory endpoint traffic recorder: per method + path
 * pattern, a ring of time buckets (requests, 5xx errors, total
 * duration, and a capped duration sample for p95).
 *
 * <p>Bounds come from {@code apiscope.graph.*}: bucket size, buckets
 * retained per endpoint, endpoints tracked, samples per bucket and
 * total bucket/sample budgets across all endpoints — the per-endpoint
 * caps alone would multiply out to tens of millions of samples. New
 * data beyond a cap is ignored and sets the {@code truncated} flag
 * instead of growing memory. Only standard HTTP methods are recorded
 * (an arbitrary method string must not mint series). Recording locks
 * only the one series it touches; a snapshot copies series one at a
 * time, so it never blocks recording of other endpoints.
 * {@link #record} never throws — traffic recording must never break
 * a host request.</p>
 */
public class TrafficRecorder {

    /** Default duration samples kept per bucket for the p95 estimate. */
    static final int MAX_SAMPLES_PER_BUCKET = 128;
    static final int MAX_TOTAL_BUCKETS = 25_000;
    static final int MAX_TOTAL_SAMPLES = 250_000;
    static final int MAX_PATH_LENGTH = 512;
    private static final Set<String> METHODS = Set.of(
            "GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS",
            "TRACE");

    private final int bucketSeconds;
    private final int retentionBuckets;
    private final int maxEndpoints;
    private final int maxSamplesPerBucket;
    private final int maxTotalBuckets;
    private final int maxTotalSamples;
    private final long bucketMs;

    /** Guards only the series map; series data has its own lock. */
    private final Object lock = new Object();
    private final Map<String, Series> seriesByKey = new LinkedHashMap<>();
    private final AtomicInteger totalBuckets = new AtomicInteger();
    private final AtomicInteger totalSamples = new AtomicInteger();
    private volatile boolean truncated;

    public TrafficRecorder(int bucketSeconds, int retentionBuckets,
                           int maxEndpoints) {
        this(bucketSeconds, retentionBuckets, maxEndpoints,
                MAX_SAMPLES_PER_BUCKET, MAX_TOTAL_BUCKETS,
                MAX_TOTAL_SAMPLES);
    }

    public TrafficRecorder(int bucketSeconds, int retentionBuckets,
                           int maxEndpoints, int maxSamplesPerBucket,
                           int maxTotalBuckets, int maxTotalSamples) {
        this.bucketSeconds = bucketSeconds > 0 ? bucketSeconds : 10;
        this.retentionBuckets = retentionBuckets > 0 ? retentionBuckets : 180;
        this.maxEndpoints = maxEndpoints > 0 ? maxEndpoints : 500;
        this.maxSamplesPerBucket = maxSamplesPerBucket > 0
                ? maxSamplesPerBucket : MAX_SAMPLES_PER_BUCKET;
        this.maxTotalBuckets = maxTotalBuckets > 0
                ? maxTotalBuckets : MAX_TOTAL_BUCKETS;
        this.maxTotalSamples = maxTotalSamples > 0
                ? maxTotalSamples : MAX_TOTAL_SAMPLES;
        this.bucketMs = this.bucketSeconds * 1000L;
    }

    int totalBuckets() { return totalBuckets.get(); }
    int totalSamples() { return totalSamples.get(); }

    public int bucketSeconds() { return bucketSeconds; }
    public int retentionBuckets() { return retentionBuckets; }
    public int maxEndpoints() { return maxEndpoints; }

    /** Snapshot result: endpoints in the window plus the cap flag. */
    public record Snapshot(List<TrafficResponse.Endpoint> endpoints, boolean truncated) {}

    private static final class Bucket {
        final long startEpochMs;
        long requests;
        long errors;
        long sumMs;
        final List<Long> samples = new ArrayList<>();

        Bucket(long startEpochMs) {
            this.startEpochMs = startEpochMs;
        }
    }

    private static final class Series {
        final String method;
        final String path;
        final LinkedList<Bucket> buckets = new LinkedList<>();
        /** Newest bucket start; read lock-free by idle expiry. */
        volatile long lastBucketStart = Long.MIN_VALUE;

        Series(String method, String path) {
            this.method = method;
            this.path = path;
        }
    }

    /**
     * Records one request. {@code pathPattern} is the matched route
     * pattern (for example {@code /api/users/{id}}), never a raw URL.
     * Swallows every failure.
     */
    public void record(String method, String pathPattern, int status,
                       long durationMs, long nowMs) {
        try {
            if (method == null || pathPattern == null
                    || pathPattern.isBlank()
                    || pathPattern.length() > MAX_PATH_LENGTH) return;
            String normalisedMethod = method.toUpperCase(Locale.ROOT);
            if (!METHODS.contains(normalisedMethod)) return;
            String key = normalisedMethod + " " + pathPattern;
            long bucketStart = Math.floorDiv(nowMs, bucketMs) * bucketMs;
            Series series;
            synchronized (lock) {
                series = seriesByKey.get(key);
                if (series == null) {
                    // Idle series expire after the retention window, so
                    // the cap is not held forever by the first
                    // endpoints seen.
                    expireIdleSeries(bucketStart);
                    if (seriesByKey.size() >= maxEndpoints) {
                        truncated = true;
                        return;
                    }
                    series = new Series(normalisedMethod, pathPattern);
                    seriesByKey.put(key, series);
                }
            }
            synchronized (series) {
                Bucket bucket = bucketFor(series, bucketStart);
                if (bucket == null) return; // too old / over budget
                bucket.requests++;
                if (status >= 500) bucket.errors++;
                long duration = Math.max(0, durationMs);
                bucket.sumMs += duration;
                addSample(bucket, duration);
            }
        } catch (Throwable ignored) {
            // Recording must never break the host request.
        }
    }

    /**
     * Finds or appends the bucket for a start time, applying
     * retention and the total-bucket budget. Caller holds the series
     * lock. Returns null when the sample is too old or over budget.
     */
    private Bucket bucketFor(Series series, long bucketStart) {
        Bucket last = series.buckets.peekLast();
        if (last == null || bucketStart > last.startEpochMs) {
            if (!claimBucket()) {
                truncated = true;
                return null;
            }
            Bucket bucket = new Bucket(bucketStart);
            series.buckets.addLast(bucket);
            series.lastBucketStart = bucketStart;
            // Drop buckets older than the retention window, and cap count.
            long oldestKept = bucketStart
                    - (long) (retentionBuckets - 1) * bucketMs;
            while (!series.buckets.isEmpty()
                    && series.buckets.peekFirst() != bucket
                    && (series.buckets.peekFirst().startEpochMs < oldestKept
                            || series.buckets.size() > retentionBuckets)) {
                dropBucket(series.buckets.pollFirst());
            }
            return bucket;
        }
        // Same bucket, or an out-of-order/clock-skewed timestamp: find
        // the existing bucket, insert a missing one in time order when
        // it is still inside the retention window, else ignore.
        long oldestKept = last.startEpochMs
                - (long) (retentionBuckets - 1) * bucketMs;
        if (bucketStart < oldestKept) return null;
        int index = series.buckets.size();
        while (index > 0) {
            Bucket bucket = series.buckets.get(index - 1);
            if (bucket.startEpochMs == bucketStart) return bucket;
            if (bucket.startEpochMs < bucketStart) break;
            index--;
        }
        if (!claimBucket()) {
            truncated = true;
            return null;
        }
        Bucket inserted = new Bucket(bucketStart);
        series.buckets.add(index, inserted);
        while (series.buckets.size() > retentionBuckets) {
            Bucket dropped = series.buckets.pollFirst();
            dropBucket(dropped);
            if (dropped == inserted) return null;
        }
        return inserted;
    }

    /** Reserves one bucket from the total budget. */
    private boolean claimBucket() {
        while (true) {
            int current = totalBuckets.get();
            if (current >= maxTotalBuckets) return false;
            if (totalBuckets.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    /** Releases a dropped bucket and its samples from the budgets. */
    private void dropBucket(Bucket bucket) {
        if (bucket == null) return;
        totalBuckets.decrementAndGet();
        totalSamples.addAndGet(-bucket.samples.size());
    }

    /**
     * Drops series whose newest bucket is older than the retention
     * window relative to {@code referenceBucketStart}. Caller holds
     * the map lock; series locks are taken one at a time to release
     * budget accounting.
     */
    private void expireIdleSeries(long referenceBucketStart) {
        long oldestKept = referenceBucketStart
                - (long) (retentionBuckets - 1) * bucketMs;
        var iterator = seriesByKey.values().iterator();
        while (iterator.hasNext()) {
            Series series = iterator.next();
            if (series.lastBucketStart < oldestKept) {
                synchronized (series) {
                    // Re-check under the series lock: a record may
                    // have landed since the volatile read.
                    if (series.lastBucketStart < oldestKept) {
                        series.buckets.forEach(this::dropBucket);
                        series.buckets.clear();
                        iterator.remove();
                    }
                }
            }
        }
        if (seriesByKey.size() < maxEndpoints
                && totalBuckets.get() < maxTotalBuckets) {
            truncated = false;
        }
    }

    /**
     * Reservoir sampling so p95 stays representative past the
     * per-bucket cap; the total-sample budget caps growth across all
     * buckets (past it, samples only replace existing ones).
     * Caller holds the series lock.
     */
    private void addSample(Bucket bucket, long durationMs) {
        if (bucket.samples.size() < maxSamplesPerBucket) {
            while (true) {
                int current = totalSamples.get();
                if (current >= maxTotalSamples) break;
                if (totalSamples.compareAndSet(current, current + 1)) {
                    bucket.samples.add(durationMs);
                    return;
                }
            }
            if (bucket.samples.isEmpty()) {
                truncated = true;
                return;
            }
        }
        long seen = bucket.requests; // already incremented
        long slot = ThreadLocalRandom.current().nextLong(seen);
        if (slot < bucket.samples.size()) {
            bucket.samples.set((int) slot, durationMs);
        }
    }

    /**
     * Endpoints with traffic in the last {@code windowMinutes},
     * busiest first. Totals/averages/p95 cover only buckets inside the
     * window; buckets are returned oldest first.
     */
    public Snapshot snapshot(int windowMinutes, long nowMs) {
        long windowMs = Math.max(1, windowMinutes) * 60_000L;
        long cutoffBucketStart =
                Math.floorDiv(nowMs - windowMs, bucketMs) * bucketMs;
        List<TrafficResponse.Endpoint> endpoints = new ArrayList<>();
        boolean wasTruncated;
        List<SeriesCopy> copies = new ArrayList<>();
        List<Series> allSeries;
        synchronized (lock) {
            expireIdleSeries(Math.floorDiv(nowMs, bucketMs) * bucketMs);
            wasTruncated = truncated;
            allSeries = new ArrayList<>(seriesByKey.values());
        }
        // Copy one series at a time under only that series' lock;
        // summarise (including the p95 sort) outside any lock, so a
        // snapshot never blocks recording of other endpoints.
        for (Series series : allSeries) {
            synchronized (series) {
                List<BucketCopy> buckets =
                        new ArrayList<>(series.buckets.size());
                for (Bucket bucket : series.buckets) {
                    buckets.add(new BucketCopy(bucket.startEpochMs,
                            bucket.requests, bucket.errors, bucket.sumMs,
                            List.copyOf(bucket.samples)));
                }
                copies.add(new SeriesCopy(series.method, series.path,
                        buckets));
            }
        }
        for (SeriesCopy series : copies) {
            TrafficResponse.Endpoint endpoint =
                    summarise(series, cutoffBucketStart);
            if (endpoint != null) endpoints.add(endpoint);
        }
        endpoints.sort((a, b) -> {
            int byTotal = Long.compare(b.totalRequests(), a.totalRequests());
            if (byTotal != 0) return byTotal;
            int byPath = a.path().compareTo(b.path());
            return byPath != 0 ? byPath : a.method().compareTo(b.method());
        });
        return new Snapshot(List.copyOf(endpoints), wasTruncated);
    }

    private record BucketCopy(long startEpochMs, long requests, long errors,
                              long sumMs, List<Long> samples) {}

    private record SeriesCopy(String method, String path,
                              List<BucketCopy> buckets) {}

    private TrafficResponse.Endpoint summarise(SeriesCopy series, long cutoffBucketStart) {
        long total = 0;
        long errors = 0;
        long sumMs = 0;
        List<Long> samples = new ArrayList<>();
        List<TrafficResponse.Bucket> buckets = new ArrayList<>();
        for (BucketCopy bucket : series.buckets()) {
            if (bucket.startEpochMs() < cutoffBucketStart) continue;
            total += bucket.requests();
            errors += bucket.errors();
            sumMs += bucket.sumMs();
            samples.addAll(bucket.samples());
            buckets.add(new TrafficResponse.Bucket(
                    bucket.startEpochMs(), bucket.requests(), bucket.errors(),
                    bucket.requests() == 0 ? 0.0
                            : round1((double) bucket.sumMs() / bucket.requests())));
        }
        if (total == 0) return null;
        return new TrafficResponse.Endpoint(
                series.method(), series.path(), total, errors,
                round4((double) errors / total),
                round1((double) sumMs / total),
                round1(p95(samples)),
                buckets);
    }

    private static double p95(List<Long> samples) {
        if (samples.isEmpty()) return 0.0;
        List<Long> sorted = new ArrayList<>(samples);
        sorted.sort(Long::compareTo);
        int index = (int) Math.ceil(0.95 * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(index, sorted.size() - 1)));
    }

    private static double round1(double value) {
        return Math.round(value * 10.0) / 10.0;
    }

    private static double round4(double value) {
        return Math.round(value * 10_000.0) / 10_000.0;
    }
}
