package com.apiscope.core.graph;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Audit hardening: total traffic budgets and method whitelist.
 */
class TrafficRecorderHardeningTest {

    private static final long T0 = 1_700_000_000_000L;

    @Test
    void arbitraryMethodsDoNotMintSeries() {
        TrafficRecorder recorder = new TrafficRecorder(10, 180, 500);
        recorder.record("BREW", "/api/orders", 200, 10, T0);
        recorder.record("GET; DROP", "/api/orders", 200, 10, T0);
        recorder.record(null, "/api/orders", 200, 10, T0);
        recorder.record("get", "/api/orders", 200, 10, T0);
        var snapshot = recorder.snapshot(60, T0 + 1000);
        assertThat(snapshot.endpoints()).hasSize(1);
        assertThat(snapshot.endpoints().get(0).method()).isEqualTo("GET");
    }

    @Test
    void totalBucketBudgetCapsGrowth() {
        // 2 endpoints, 3 total buckets across both.
        TrafficRecorder recorder =
                new TrafficRecorder(10, 180, 2, 128, 3, 250_000);
        recorder.record("GET", "/api/a", 200, 10, T0);
        recorder.record("GET", "/api/a", 200, 10, T0 + 10_000);
        recorder.record("GET", "/api/b", 200, 10, T0);
        recorder.record("GET", "/api/b", 200, 10, T0 + 10_000);
        assertThat(recorder.totalBuckets()).isEqualTo(3);
        assertThat(recorder.snapshot(60, T0 + 20_000).truncated())
                .isTrue();
    }

    @Test
    void totalSampleBudgetCapsGrowth() {
        TrafficRecorder recorder =
                new TrafficRecorder(10, 180, 500, 128, 25_000, 5);
        for (int i = 0; i < 50; i++) {
            recorder.record("GET", "/api/a", 200, 10 + i, T0);
        }
        assertThat(recorder.totalSamples()).isEqualTo(5);
        // Counts are still recorded even when samples are capped.
        var endpoint = recorder.snapshot(60, T0 + 1000)
                .endpoints().get(0);
        assertThat(endpoint.totalRequests()).isEqualTo(50);
    }

    @Test
    void expiredBucketsReleaseBudget() {
        TrafficRecorder recorder =
                new TrafficRecorder(10, 2, 500, 128, 25_000, 250_000);
        for (int i = 0; i < 6; i++) {
            recorder.record("GET", "/api/a", 200, 10, T0 + i * 10_000L);
        }
        // Retention keeps 2 buckets; the rest released their budget.
        assertThat(recorder.totalBuckets()).isEqualTo(2);
        assertThat(recorder.totalSamples()).isEqualTo(2);
    }
}
