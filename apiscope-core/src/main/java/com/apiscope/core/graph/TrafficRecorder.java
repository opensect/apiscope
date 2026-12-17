package com.apiscope.core.graph;

import java.util.ArrayList;
import java.util.LinkedList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Bounded in-memory endpoint traffic recorder: per method + path
 * pattern, a ring of time buckets (requests, 5xx errors, total
 * duration, and a capped duration sample for p95).
 *
 * <p>Bounds come from {@code apiscope.graph.*}: bucket size, buckets
 * retained per endpoint and the maximum number of endpoints tracked.
 * New endpoints beyond the cap are ignored and set the
 * {@code truncated} flag instead of growing memory. Recording is
 * synchronized and cheap, and {@link #record} never throws — traffic
 * recording must never break a host request.</p>
 */
public class TrafficRecorder {

    /** Duration samples kept per bucket for the p95 estimate. */
    static final int MAX_SAMPLES_PER_BUCKET = 256;

    private final int bucketSeconds;
    private final int retentionBuckets;
    private final int maxEndpoints;
    private final long bucketMs;

    private final Object lock = new Object();
    private final Map<String, Series> seriesByKey = new LinkedHashMap<>();
    private boolean truncated;

    public TrafficRecorder(int bucketSeconds, int retentionBuckets, int maxEndpoints) {
        this.bucketSeconds = bucketSeconds > 0 ? bucketSeconds : 10;
        this.retentionBuckets = retentionBuckets > 0 ? retentionBuckets : 180;
        this.maxEndpoints = maxEndpoints > 0 ? maxEndpoints : 500;
        this.bucketMs = this.bucketSeconds * 1000L;
    }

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
            if (method == null || pathPattern == null || pathPattern.isBlank()) return;
            String normalisedMethod = method.toUpperCase(Locale.ROOT);
            String key = normalisedMethod + " " + pathPattern;
            long bucketStart = Math.floorDiv(nowMs, bucketMs) * bucketMs;
            synchronized (lock) {
                Series series = seriesByKey.get(key);
                if (series == null) {
                    // Idle series expire after the retention window, so the
                    // cap is not held forever by the first endpoints seen.
                    expireIdleSeries(bucketStart);
                    if (seriesByKey.size() >= maxEndpoints) {
                        truncated = true;
                        return;
                    }
                    series = new Series(normalisedMethod, pathPattern);
                    seriesByKey.put(key, series);
                }
                Bucket bucket = bucketFor(series, bucketStart);
                if (bucket == null) return; // too old / clock skew beyond retention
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

    /** Finds or appends the bucket for a start time, applying retention. */
    private Bucket bucketFor(Series series, long bucketStart) {
        Bucket last = series.buckets.peekLast();
        if (last == null || bucketStart > last.startEpochMs) {
            Bucket bucket = new Bucket(bucketStart);
            series.buckets.addLast(bucket);
            // Drop buckets older than the retention window, and cap count.
            long oldestKept = bucketStart - (long) (retentionBuckets - 1) * bucketMs;
            while (!series.buckets.isEmpty()
                    && (series.buckets.peekFirst().startEpochMs < oldestKept
                            || series.buckets.size() > retentionBuckets)) {
                series.buckets.pollFirst();
            }
            return bucket;
        }
        // Same bucket, or an out-of-order/clock-skewed timestamp: find the
        // existing bucket, insert a missing one in time order when it is
        // still inside the retention window, else ignore the sample.
        long oldestKept = last.startEpochMs - (long) (retentionBuckets - 1) * bucketMs;
        if (bucketStart < oldestKept) return null;
        int index = series.buckets.size();
        while (index > 0) {
            Bucket bucket = series.buckets.get(index - 1);
            if (bucket.startEpochMs == bucketStart) return bucket;
            if (bucket.startEpochMs < bucketStart) break;
            index--;
        }
        Bucket inserted = new Bucket(bucketStart);
        series.buckets.add(index, inserted);
        while (series.buckets.size() > retentionBuckets) {
            series.buckets.pollFirst();
        }
        return series.buckets.contains(inserted) ? inserted : null;
    }

    /**
     * Drops series whose newest bucket is older than the retention
     * window relative to {@code referenceBucketStart}. Caller holds lock.
     */
    private void expireIdleSeries(long referenceBucketStart) {
        long oldestKept = referenceBucketStart
                - (long) (retentionBuckets - 1) * bucketMs;
        seriesByKey.values().removeIf(series -> {
            Bucket last = series.buckets.peekLast();
            return last == null || last.startEpochMs < oldestKept;
        });
        if (seriesByKey.size() < maxEndpoints) truncated = false;
    }

    /** Reservoir sampling so p95 stays representative past the cap. */
    private static void addSample(Bucket bucket, long durationMs) {
        if (bucket.samples.size() < MAX_SAMPLES_PER_BUCKET) {
            bucket.samples.add(durationMs);
            return;
        }
        long seen = bucket.requests; // already incremented for this request
        long slot = ThreadLocalRandom.current().nextLong(seen);
        if (slot < MAX_SAMPLES_PER_BUCKET) {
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
        synchronized (lock) {
            expireIdleSeries(Math.floorDiv(nowMs, bucketMs) * bucketMs);
            wasTruncated = truncated;
            // Copy under the lock; summarise (including the p95 sort)
            // outside it so recording is never blocked by a snapshot.
            for (Series series : seriesByKey.values()) {
                List<BucketCopy> buckets = new ArrayList<>(series.buckets.size());
                for (Bucket bucket : series.buckets) {
                    buckets.add(new BucketCopy(bucket.startEpochMs,
                            bucket.requests, bucket.errors, bucket.sumMs,
                            List.copyOf(bucket.samples)));
                }
                copies.add(new SeriesCopy(series.method, series.path, buckets));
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
