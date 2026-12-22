package com.apiscope.core.aiservice.embedded;

import com.apiscope.core.aiservice.AiServiceEndpointProvider;
import com.apiscope.core.config.ApiScopeProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Audit hardening for the embedded child: restart budget consumption,
 * recovery re-trigger, authenticated health probe, environment
 * allowlist, redaction, bounded logs and timed file locks.
 */
class EmbeddedHardeningTest {

    @TempDir
    Path tempDir;

    @Test
    void startFailuresConsumeRestartBudgetAndStop() throws Exception {
        AtomicInteger launches = new AtomicInteger();
        var manager = new EmbeddedAiServiceManager(
                settings(tempDir, 2, 60),
                discovery(true),
                new EmbeddedBundleExtractor(() -> bundleBytes()),
                (command, environment, dir) -> {
                    launches.incrementAndGet();
                    throw new IOException("boom");
                },
                (baseUri, token, timeout) -> true);
        try {
            awaitState(manager, AiServiceEndpointProvider.State.UNAVAILABLE);
            // Initial attempt + 2 restarts, then it gives up: a failed
            // start must consume budget, not loop forever.
            assertThat(launches).hasValue(3);
            Thread.sleep(300);
            assertThat(launches).hasValue(3);
        } finally {
            manager.shutdown();
        }
    }

    @Test
    void unavailableIsRetriggerableOnNextUse() throws Exception {
        AtomicBoolean pythonPresent = new AtomicBoolean(false);
        FakeProcess process = new FakeProcess();
        var manager = new EmbeddedAiServiceManager(
                settings(tempDir, 0, 60),
                new PythonDiscovery((command, timeout) -> {
                    if (!pythonPresent.get()) {
                        throw new IOException("not found");
                    }
                    return new PythonDiscovery.Result(0, "3.12.1");
                }, false),
                new EmbeddedBundleExtractor(() -> bundleBytes()),
                (command, environment, dir) -> {
                    if (command.contains("-c")) {
                        FakeProcess check = new FakeProcess();
                        check.exit();
                        return check;
                    }
                    return process;
                },
                (baseUri, token, timeout) -> true);
        try {
            awaitState(manager, AiServiceEndpointProvider.State.UNAVAILABLE);
            pythonPresent.set(true);
            manager.ensureStarted();
            awaitState(manager, AiServiceEndpointProvider.State.READY);
        } finally {
            manager.shutdown();
        }
    }

    @Test
    void stableChildEarnsFreshRestartBudget() throws Exception {
        AtomicInteger launches = new AtomicInteger();
        java.util.List<FakeProcess> processes =
                new java.util.concurrent.CopyOnWriteArrayList<>();
        // Budget 0 and stable-reset 0s: a child that reached READY
        // and then exits is restarted despite the exhausted budget.
        var manager = new EmbeddedAiServiceManager(
                settings(tempDir, 0, 0),
                discovery(true),
                new EmbeddedBundleExtractor(() -> bundleBytes()),
                (command, environment, dir) -> {
                    if (command.contains("-c")) {
                        FakeProcess check = new FakeProcess();
                        check.exit();
                        return check;
                    }
                    launches.incrementAndGet();
                    FakeProcess process = new FakeProcess();
                    processes.add(process);
                    return process;
                },
                (baseUri, token, timeout) -> true);
        try {
            awaitState(manager, AiServiceEndpointProvider.State.READY);
            processes.get(0).exit();
            long deadline = System.nanoTime()
                    + Duration.ofSeconds(5).toNanos();
            while (launches.get() < 2 && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertThat(launches).hasValue(2);
            awaitState(manager, AiServiceEndpointProvider.State.READY);
        } finally {
            manager.shutdown();
        }
    }

    @Test
    void shutdownDuringLaunchDestroysJustLaunchedChild() throws Exception {
        // Lazy start so the manager reference exists before the launch;
        // the launcher then simulates shutdown beginning while the
        // child launch is in flight.
        var embedded = new ApiScopeProperties.AiService.Embedded(
                true, tempDir.toString(), "python3", 0, false,
                10, 5, 20, 0, 0, 0, 1, 2000, 2, 60, 300, 100);
        var settings = new ApiScopeProperties.AiService(true,
                ApiScopeProperties.AiService.Mode.EMBEDDED,
                ApiScopeProperties.AiService.DEFAULT_BASE_URL, null,
                embedded, ApiScopeProperties.AiService.Resilience.defaults(),
                2, 120, 300, 2, 5, 5, 60, 0);
        FakeProcess child = new FakeProcess();
        var managerRef = new java.util.concurrent.atomic
                .AtomicReference<EmbeddedAiServiceManager>();
        var manager = new EmbeddedAiServiceManager(
                settings, discovery(true),
                new EmbeddedBundleExtractor(() -> bundleBytes()),
                (command, environment, dir) -> {
                    if (command.contains("-c")) {
                        FakeProcess check = new FakeProcess();
                        check.exit();
                        return check;
                    }
                    managerRef.get().shutdown();
                    return child;
                },
                (baseUri, token, timeout) -> true);
        managerRef.set(manager);
        manager.ensureStarted();
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (child.isAlive() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertThat(child.isAlive()).isFalse();
        assertThat(manager.snapshot().state())
                .isNotEqualTo(AiServiceEndpointProvider.State.READY);
        manager.shutdown();
    }

    @Test
    void healthProbeRequiresTokenProof() {
        // Composition test via the probe seam: /ready alone (which an
        // impostor squatting on the port can answer) is not enough;
        // the authenticated index endpoint must accept this launch's
        // token.
        EmbeddedAiServiceManager.ProbeFn impostor = (uri, token, timeout) ->
                uri.getPath().equals("/ready")
                        || "launch-token".equals(token);
        URI base = URI.create("http://127.0.0.1:8765");
        assertThat(EmbeddedAiServiceManager.probeHealth(base,
                "wrong-token", Duration.ofSeconds(2), impostor)).isFalse();
        assertThat(EmbeddedAiServiceManager.probeHealth(base,
                "launch-token", Duration.ofSeconds(2), impostor)).isTrue();
        // Not ready at all also fails, token or not.
        assertThat(EmbeddedAiServiceManager.probeHealth(base,
                "launch-token", Duration.ofSeconds(2),
                (uri, token, timeout) -> false)).isFalse();
    }

    @Test
    void childEnvironmentIsAllowlisted() {
        Map<String, String> host = Map.of(
                "PATH", "/usr/bin",
                "HOME", "/home/dev",
                "DATABASE_PASSWORD", "hunter2",
                "AWS_SECRET_ACCESS_KEY", "aws-secret",
                "GEMINI_API_KEY", "gemini-key",
                "APISCOPE_LLM_PROVIDER", "gemini",
                "APISCOPE_AI_TOKEN", "host-token",
                "PYTHONPATH", "/evil");
        Map<String, String> service = ChildEnvironment.forService(host,
                Map.of("APISCOPE_AI_TOKEN", "launch-token"));
        assertThat(service)
                .containsEntry("PATH", "/usr/bin")
                .containsEntry("GEMINI_API_KEY", "gemini-key")
                .containsEntry("APISCOPE_LLM_PROVIDER", "gemini")
                .containsEntry("APISCOPE_AI_TOKEN", "launch-token")
                .doesNotContainKeys("DATABASE_PASSWORD",
                        "AWS_SECRET_ACCESS_KEY", "PYTHONPATH");

        Map<String, String> pip = ChildEnvironment.forPip(Map.of(
                "PATH", "/usr/bin",
                "GEMINI_API_KEY", "gemini-key",
                "PIP_INDEX_URL", "https://pypi.example/simple",
                "DATABASE_PASSWORD", "hunter2"));
        assertThat(pip)
                .containsEntry("PIP_INDEX_URL",
                        "https://pypi.example/simple")
                .doesNotContainKeys("GEMINI_API_KEY",
                        "DATABASE_PASSWORD");
    }

    @Test
    void snapshotToStringMasksToken() {
        var snapshot = new AiServiceEndpointProvider.Snapshot(true,
                ApiScopeProperties.AiService.Mode.EMBEDDED,
                AiServiceEndpointProvider.State.READY,
                URI.create("http://127.0.0.1:8765"), "launch-secret",
                null);
        assertThat(snapshot.toString())
                .doesNotContain("launch-secret")
                .contains("token=***");
    }

    @Test
    void redactorHandlesJsonQuotedKeysAndUrlUserinfo() {
        String line = "{\"apiKey\": \"sk-live-123\", 'token': 'abc def',"
                + " \"url\": \"https://user:p4ss@db.example/x\","
                + " X-APIScope-AI-Token: tok-123}";
        String safe = SecretRedactor.redact(line, null, 500);
        assertThat(safe).doesNotContain("sk-live-123", "abc def",
                "p4ss", "tok-123");
        assertThat(safe).contains("https://***@db.example/x");
    }

    @Test
    void logPumpBoundsLinesAndRateLimits() throws Exception {
        String longLine = "x".repeat(5000);
        assertThat(ChildLogPump.readBoundedLine(
                new StringReader(longLine + "\nnext\n"), 100))
                .hasSizeLessThan(120)
                .endsWith("[truncated]");

        AtomicInteger clock = new AtomicInteger(0);
        var limiter = new ChildLogPump.RateLimiter(2, clock::get);
        assertThat(limiter.tryAcquire()).isEqualTo(0);
        assertThat(limiter.tryAcquire()).isEqualTo(0);
        assertThat(limiter.tryAcquire()).isEqualTo(-1);
        assertThat(limiter.tryAcquire()).isEqualTo(-1);
        clock.set(1500);
        // First line of the next window reports the dropped count.
        assertThat(limiter.tryAcquire()).isEqualTo(2);
    }

    @Test
    void fileLockTimesOutInsteadOfWaitingForever() throws Exception {
        Path lockFile = tempDir.resolve("cache.lock");
        try (FileChannel first = FileChannel.open(lockFile,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var held = first.lock();
             FileChannel second = FileChannel.open(lockFile,
                     StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            assertThatThrownBy(() -> FileLocks.acquire(second,
                    Duration.ofMillis(200), "use the cache"))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("another APIScope instance");
        }
        try (FileChannel channel = FileChannel.open(lockFile,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = FileLocks.acquire(channel,
                     Duration.ofSeconds(2), "use the cache")) {
            assertThat(lock).isNotNull();
        }
    }

    @Test
    void venvCaptureKeepsOnlyCappedTail() {
        byte[] noise = "a".repeat(100_000).getBytes();
        String captured = EmbeddedVenvPreparer.captureCapped(
                new java.io.ByteArrayInputStream(noise), 1024).join();
        assertThat(captured).hasSize(1024);
    }

    @Test
    void pythonDiscoveryDrainsPipeWithoutDeadlock() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                Files.exists(Path.of("/bin/sh")));
        var result = PythonDiscovery.runProcess(
                List.of("/bin/sh", "-c",
                        "yes 0123456789 | head -c 200000"),
                Duration.ofSeconds(10));
        assertThat(result.exitCode()).isEqualTo(0);
        assertThat(result.output().length()).isLessThanOrEqualTo(8192);
    }

    @Test
    void destroyTreeKillsDescendants() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                Files.exists(Path.of("/bin/sh")));
        Process process = new ProcessBuilder("/bin/sh", "-c",
                "sleep 30 & wait").start();
        Thread.sleep(300);
        var descendants = process.descendants().toList();
        assertThat(descendants).isNotEmpty();
        ProcessTrees.destroyTree(process, Duration.ofSeconds(2));
        assertThat(process.waitFor(5, TimeUnit.SECONDS)).isTrue();
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (descendants.stream().anyMatch(ProcessHandle::isAlive)
                && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        assertThat(descendants)
                .noneMatch(ProcessHandle::isAlive);
    }

    private static PythonDiscovery discovery(boolean present) {
        return new PythonDiscovery((command, timeout) -> {
            if (!present) throw new IOException("not found");
            return new PythonDiscovery.Result(0, "3.12.1");
        }, false);
    }

    private static ApiScopeProperties.AiService settings(
            Path cacheDir, int restartMaxAttempts, int stableResetSeconds) {
        var embedded = new ApiScopeProperties.AiService.Embedded(
                false, cacheDir.toString(), "python3", 0, false,
                10, 5, 20, restartMaxAttempts, 0, 0, 1, 2000,
                2, stableResetSeconds, 300, 100);
        return new ApiScopeProperties.AiService(true,
                ApiScopeProperties.AiService.Mode.EMBEDDED,
                ApiScopeProperties.AiService.DEFAULT_BASE_URL, null,
                embedded, ApiScopeProperties.AiService.Resilience.defaults(),
                2, 120, 300, 2, 5, 5, 60, 0);
    }

    private static void awaitState(EmbeddedAiServiceManager manager,
                                   AiServiceEndpointProvider.State state)
            throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (manager.snapshot().state() == state) return;
            Thread.sleep(10);
        }
        throw new AssertionError("state never became " + state
                + ": " + manager.snapshot());
    }

    private static byte[] bundleBytes() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("__main__.py"));
            zip.write("# main\n".getBytes());
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("apiscope_ai/__main__.py"));
            zip.write("# service\n".getBytes());
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("requirements-embedded.txt"));
            zip.write("uvicorn==0.58.0\n".getBytes());
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }

    private static final class FakeProcess extends Process {
        volatile boolean alive = true;

        void exit() {
            alive = false;
        }

        @Override public OutputStream getOutputStream() {
            return OutputStream.nullOutputStream();
        }
        @Override public InputStream getInputStream() {
            return InputStream.nullInputStream();
        }
        @Override public InputStream getErrorStream() {
            return InputStream.nullInputStream();
        }
        @Override public int waitFor() throws InterruptedException {
            while (alive) Thread.sleep(5);
            return 0;
        }
        @Override public boolean waitFor(long timeout, TimeUnit unit)
                throws InterruptedException {
            long deadline = System.nanoTime() + unit.toNanos(timeout);
            while (alive && System.nanoTime() < deadline) Thread.sleep(5);
            return !alive;
        }
        @Override public int exitValue() {
            if (alive) throw new IllegalThreadStateException();
            return 0;
        }
        @Override public void destroy() {
            alive = false;
        }
        @Override public Process destroyForcibly() {
            alive = false;
            return this;
        }
        @Override public boolean isAlive() {
            return alive;
        }
    }
}
