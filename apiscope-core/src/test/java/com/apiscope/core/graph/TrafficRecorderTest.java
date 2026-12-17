package com.apiscope.core.graph;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TrafficRecorderTest {

    private static final long T0 = 1_700_000_000_000L; // aligned to 10s buckets

    @Test
    void bucketsAggregateRequestsErrorsAndDurations() {
        TrafficRecorder recorder = new TrafficRecorder(10, 180, 500);
        recorder.record("GET", "/api/orders", 200, 100, T0);
        recorder.record("GET", "/api/orders", 500, 300, T0 + 1_000);
        recorder.record("GET", "/api/orders", 200, 200, T0 + 15_000);
        recorder.record("POST", "/api/orders", 201, 50, T0);

        var snapshot = recorder.snapshot(60, T0 + 20_000);

        assertThat(snapshot.truncated()).isFalse();
        assertThat(snapshot.endpoints()).hasSize(2);
        var get = snapshot.endpoints().get(0); // busiest first
        assertThat(get.method()).isEqualTo("GET");
        assertThat(get.totalRequests()).isEqualTo(3);
        assertThat(get.totalErrors()).isEqualTo(1);
        assertThat(get.errorRate()).isEqualTo(0.3333);
        assertThat(get.avgMs()).isEqualTo(200.0);
        assertThat(get.buckets()).hasSize(2);
        assertThat(get.buckets().get(0).startEpochMs()).isEqualTo(T0);
        assertThat(get.buckets().get(0).requests()).isEqualTo(2);
        assertThat(get.buckets().get(0).errors()).isEqualTo(1);
        assertThat(get.buckets().get(0).avgMs()).isEqualTo(200.0);
        assertThat(get.buckets().get(1).startEpochMs()).isEqualTo(T0 + 10_000);
    }

    @Test
    void windowExcludesOlderBuckets() {
        TrafficRecorder recorder = new TrafficRecorder(10, 180, 500);
        recorder.record("GET", "/api/old", 200, 10, T0);
        recorder.record("GET", "/api/new", 200, 10, T0 + 30 * 60_000L);

        var snapshot = recorder.snapshot(5, T0 + 30 * 60_000L);

        assertThat(snapshot.endpoints()).hasSize(1);
        assertThat(snapshot.endpoints().get(0).path()).isEqualTo("/api/new");
    }

    @Test
    void retentionDropsOldBuckets() {
        TrafficRecorder recorder = new TrafficRecorder(10, 3, 500);
        for (int i = 0; i < 6; i++) {
            recorder.record("GET", "/api/orders", 200, 10, T0 + i * 10_000L);
        }

        var snapshot = recorder.snapshot(60, T0 + 60_000);

        var endpoint = snapshot.endpoints().get(0);
        assertThat(endpoint.buckets()).hasSize(3);
        assertThat(endpoint.totalRequests()).isEqualTo(3);
        assertThat(endpoint.buckets().get(0).startEpochMs())
                .isEqualTo(T0 + 30_000);
    }

    @Test
    void endpointCapIgnoresNewEndpointsAndFlagsTruncated() {
        TrafficRecorder recorder = new TrafficRecorder(10, 180, 2);
        recorder.record("GET", "/api/a", 200, 10, T0);
        recorder.record("GET", "/api/b", 200, 10, T0);
        recorder.record("GET", "/api/c", 200, 10, T0);
        // Already-tracked endpoints keep recording past the cap.
        recorder.record("GET", "/api/a", 200, 10, T0);

        var snapshot = recorder.snapshot(60, T0);

        assertThat(snapshot.truncated()).isTrue();
        assertThat(snapshot.endpoints()).hasSize(2);
        assertThat(snapshot.endpoints().get(0).path()).isEqualTo("/api/a");
        assertThat(snapshot.endpoints().get(0).totalRequests()).isEqualTo(2);
    }

    @Test
    void p95ComesFromDurationSamples() {
        TrafficRecorder recorder = new TrafficRecorder(10, 180, 500);
        for (int i = 1; i <= 100; i++) {
            recorder.record("GET", "/api/orders", 200, i, T0);
        }

        var endpoint = recorder.snapshot(60, T0).endpoints().get(0);

        assertThat(endpoint.p95Ms()).isEqualTo(95.0);
        assertThat(endpoint.avgMs()).isEqualTo(50.5);
    }

    @Test
    void recordingNeverThrowsOnBadInput() {
        TrafficRecorder recorder = new TrafficRecorder(10, 180, 500);
        recorder.record(null, "/api/a", 200, 10, T0);
        recorder.record("GET", null, 200, 10, T0);
        recorder.record("GET", "  ", 200, 10, T0);
        recorder.record("get", "/api/a", 200, -5, T0);

        var snapshot = recorder.snapshot(60, T0);
        assertThat(snapshot.endpoints()).hasSize(1);
        assertThat(snapshot.endpoints().get(0).method()).isEqualTo("GET");
        assertThat(snapshot.endpoints().get(0).avgMs()).isEqualTo(0.0);
    }

    @Test
    void idleSeriesExpireSoCapIsNotHeldForever() {
        // 10s buckets, keep 3, at most 2 endpoints.
        TrafficRecorder recorder = new TrafficRecorder(10, 3, 2);
        recorder.record("GET", "/api/a", 200, 10, T0);
        recorder.record("GET", "/api/b", 200, 10, T0);
        recorder.record("GET", "/api/c", 200, 10, T0);
        assertThat(recorder.snapshot(60, T0).truncated()).isTrue();

        // After the retention window the idle series expire and a new
        // endpoint is tracked again.
        long later = T0 + 10 * 10_000L;
        recorder.record("GET", "/api/c", 200, 10, later);
        var snapshot = recorder.snapshot(60, later);
        assertThat(snapshot.truncated()).isFalse();
        assertThat(snapshot.endpoints())
                .extracting(e -> e.path()).containsExactly("/api/c");
    }

    @Test
    void outOfOrderSampleInsertsMissingBucketInOrder() {
        TrafficRecorder recorder = new TrafficRecorder(10, 180, 500);
        recorder.record("GET", "/api/orders", 200, 100, T0 + 20_000);
        recorder.record("GET", "/api/orders", 200, 100, T0); // out of order

        var endpoint = recorder.snapshot(60, T0 + 20_000).endpoints().get(0);
        assertThat(endpoint.totalRequests()).isEqualTo(2);
        assertThat(endpoint.buckets()).hasSize(2);
        assertThat(endpoint.buckets().get(0).startEpochMs()).isEqualTo(T0);
        assertThat(endpoint.buckets().get(1).startEpochMs()).isEqualTo(T0 + 20_000);
    }

}
