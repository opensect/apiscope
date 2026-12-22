package com.apiscope.core.aiservice.embedded;

import com.apiscope.core.aiservice.AiServiceBaseUrl;
import com.apiscope.core.aiservice.AiServiceEndpointProvider;
import com.apiscope.core.aiservice.AiServiceException;
import com.apiscope.core.config.ApiScopeProperties;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Owns the embedded Python AI service child process: discovery,
 * one-file zipapp extraction, launch on loopback with a random token,
 * asynchronous health wait, bounded restart with backoff, and clean
 * shutdown. Host startup never blocks on any of this — failures only
 * move the snapshot to {@code unavailable} with a plain-English reason.
 *
 * <p>External/disabled modes are represented by the same snapshot type
 * so the HTTP client has one endpoint seam (dependency inversion);
 * this manager simply does not launch anything for them.</p>
 */
@Component
public class EmbeddedAiServiceManager implements AiServiceEndpointProvider {

    private static final Logger log =
            LoggerFactory.getLogger(EmbeddedAiServiceManager.class);
    private static final String PYTHON_MISSING_MESSAGE =
            "The embedded APIScope AI service could not start because "
                    + "Python 3.11 or newer was not found. Install Python "
                    + "3.11+, set apiscope.ai-service.embedded."
                    + "python-executable, or use "
                    + "apiscope.ai-service.mode=external with a separately "
                    + "running AI service. Explorer, API Testing, Flow and "
                    + "graphs still work.";

    interface ProcessLauncher {
        Process launch(List<String> command, Map<String, String> environment,
                       Path workingDirectory) throws IOException;
    }

    interface HealthProbe {
        boolean healthy(URI baseUri, String token, Duration timeout);
    }

    private final ApiScopeProperties.AiService settings;
    private final PythonDiscovery discovery;
    private final EmbeddedBundleExtractor extractor;
    private final ProcessLauncher launcher;
    private final EmbeddedVenvPreparer venvPreparer;
    private final HealthProbe healthProbe;
    private final ScheduledExecutorService executor;
    private final AtomicReference<Snapshot> snapshot;
    private final AtomicBoolean startRequested = new AtomicBoolean();
    private final AtomicBoolean shuttingDown = new AtomicBoolean();
    /** Guards startInProgress/unavailableAt/shutdownHook transitions. */
    private final Object lifecycleLock = new Object();
    private boolean startInProgress;
    private Instant unavailableAt;
    private Thread shutdownHook;
    private volatile Process process;
    private volatile int restartAttempt;
    private volatile Instant readyAt;
    private volatile long lastStartupMillis = -1;

    @Autowired
    public EmbeddedAiServiceManager(ApiScopeProperties properties) {
        this(properties.aiService(), new PythonDiscovery(),
                new EmbeddedBundleExtractor(),
                EmbeddedAiServiceManager::launchProcess,
                EmbeddedAiServiceManager::probeHealth);
    }

    EmbeddedAiServiceManager(ApiScopeProperties.AiService settings,
                             PythonDiscovery discovery,
                             EmbeddedBundleExtractor extractor,
                             ProcessLauncher launcher,
                             HealthProbe healthProbe) {
        this.settings = settings;
        this.discovery = discovery;
        this.extractor = extractor;
        this.launcher = launcher;
        this.venvPreparer = new EmbeddedVenvPreparer(
                settings.embedded(), launcher);
        this.healthProbe = healthProbe;
        this.executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable,
                    "apiscope-embedded-ai-service");
            thread.setDaemon(true);
            return thread;
        });
        this.snapshot = new AtomicReference<>(initialSnapshot());
        if (settings.effectiveMode()
                == ApiScopeProperties.AiService.Mode.EMBEDDED
                && !settings.embedded().lazy()) {
            ensureStarted();
        }
    }

    private Snapshot initialSnapshot() {
        var mode = settings.effectiveMode();
        return switch (mode) {
            case DISABLED -> new Snapshot(false, mode, State.DISABLED,
                    null, null, AiServiceException.DISABLED_MESSAGE);
            case EXTERNAL -> externalSnapshot();
            case EMBEDDED -> new Snapshot(true, mode,
                    settings.embedded().lazy()
                            ? State.UNAVAILABLE : State.STARTING,
                    null, null,
                    settings.embedded().lazy()
                            ? "The embedded AI service starts automatically "
                                    + "on first AI use."
                            : "The embedded AI service is starting "
                                    + "automatically.");
        };
    }

    private Snapshot externalSnapshot() {
        URI uri = AiServiceBaseUrl.parse(settings.baseUrl());
        AiServiceBaseUrl.warnIfCleartextRemote(log, uri);
        return new Snapshot(true,
                ApiScopeProperties.AiService.Mode.EXTERNAL,
                uri == null ? State.UNAVAILABLE : State.EXTERNAL,
                uri, settings.token(),
                uri == null ? AiServiceException.UNAVAILABLE_MESSAGE : null);
    }

    @Override
    public Snapshot snapshot() {
        return snapshot.get();
    }

    /**
     * Starts the child when needed. Also the recovery path: after the
     * service gave up ({@code UNAVAILABLE} — Python missing or the
     * restart budget exhausted) the next AI use re-triggers a fresh
     * start with a fresh budget, so installing Python or fixing the
     * cause needs no app restart. Re-triggers are cooled down by
     * {@code restart-initial-delay-seconds} so repeated AI calls
     * against a still-missing Python do not spawn discovery probes
     * back to back.
     */
    @Override
    public void ensureStarted() {
        if (settings.effectiveMode()
                != ApiScopeProperties.AiService.Mode.EMBEDDED
                || shuttingDown.get()) {
            return;
        }
        synchronized (lifecycleLock) {
            if (startInProgress
                    || snapshot.get().state() == State.READY) {
                return;
            }
            if (unavailableAt != null) {
                long cooldownSeconds =
                        settings.embedded().restartInitialDelaySeconds();
                if (Instant.now().isBefore(unavailableAt
                        .plusSeconds(cooldownSeconds))) {
                    return;
                }
            }
            startRequested.set(true);
            startInProgress = true;
            unavailableAt = null;
            restartAttempt = 0;
            registerShutdownHookLocked();
            snapshot.set(new Snapshot(true,
                    ApiScopeProperties.AiService.Mode.EMBEDDED,
                    State.STARTING, null, null,
                    "The embedded AI service is starting automatically."));
        }
        try {
            executor.execute(() -> startAttempt(0));
        } catch (RejectedExecutionException ex) {
            // Executor shut down concurrently (host stopping).
            synchronized (lifecycleLock) {
                startInProgress = false;
            }
            if (!shuttingDown.get()) {
                unavailable("The embedded APIScope AI service could not "
                        + "start. Explorer, API Testing, Flow and graphs "
                        + "still work.");
            }
        }
    }

    private void registerShutdownHookLocked() {
        if (shutdownHook != null) return;
        Thread hook = new Thread(this::shutdown,
                "apiscope-embedded-ai-shutdown");
        try {
            Runtime.getRuntime().addShutdownHook(hook);
            shutdownHook = hook;
        } catch (IllegalStateException ignored) {
            // JVM already shutting down.
        }
    }

    /** Diagnostics for status/reporting; never includes the token. */
    public Map<String, Object> diagnostics() {
        Process current = process;
        return Map.of(
                "mode", settings.effectiveMode().wireName(),
                "state", snapshot.get().state().wireName(),
                "childRunning", current != null && current.isAlive(),
                "childPid", current != null && current.isAlive()
                        ? current.pid() : -1L,
                "restartAttempt", restartAttempt,
                "lastStartupMillis", lastStartupMillis,
                "readyAt", readyAt == null ? "" : readyAt.toString());
    }

    private void startAttempt(int attempt) {
        if (shuttingDown.get()) return;
        long startedNanos = System.nanoTime();
        try {
            var interpreter = discovery.discover(
                    settings.embedded().pythonExecutable());
            if (interpreter.isEmpty()) {
                unavailable(PYTHON_MISSING_MESSAGE);
                log.warn("[APIScope] {}", PYTHON_MISSING_MESSAGE);
                return;
            }
            Path cacheRoot = settings.embedded().cacheDir() == null
                    ? EmbeddedBundleExtractor.defaultCacheRoot()
                    : Path.of(settings.embedded().cacheDir());
            var extracted = extractor.extract(cacheRoot,
                    Duration.ofSeconds(settings.embedded()
                            .fileLockTimeoutSeconds()));
            List<String> pythonCommand = venvPreparer.prepare(
                    interpreter.get(), extracted, cacheRoot);
            int port = settings.embedded().port() == 0
                    ? freePort() : settings.embedded().port();
            String token = randomToken();
            Path dataDir = instanceDataDir(cacheRoot);
            Files.createDirectories(dataDir);
            Map<String, String> environment = childEnvironment(
                    port, token, dataDir);
            List<String> command = new ArrayList<>(pythonCommand);
            command.addAll(List.of("-I", "-B",
                    extracted.bundleFile().toAbsolutePath().toString()));
            // One clear launch line for endpoint-security allowlists:
            // exact command (argument array, never a shell), working
            // directory and loopback-only binding. No token/secrets.
            log.info("[APIScope] Launching embedded AI service child "
                    + "process: {} (working directory {}, loopback "
                    + "127.0.0.1:{} only).",
                    String.join(" ", command), dataDir, port);
            // Shutdown race: re-check immediately before launching —
            // discovery/extraction/venv setup above can take a while,
            // and a host that began stopping meanwhile must not get a
            // fresh child process.
            if (shuttingDown.get()) return;
            Process child = launcher.launch(command, environment, dataDir);
            process = child;
            if (shuttingDown.get()) {
                // Shutdown began while the launch was in flight and
                // may already have looked for (and missed) the child:
                // destroy the just-launched process ourselves instead
                // of leaving it running past host shutdown.
                if (process == child) process = null;
                stopProcess(child, Duration.ofSeconds(
                        settings.embedded().shutdownTimeoutSeconds()));
                return;
            }
            pumpLogs(child, token);
            URI baseUri = URI.create("http://127.0.0.1:" + port);
            if (!awaitHealthy(child, baseUri, token)) {
                stopProcess(child, Duration.ofSeconds(2));
                throw new IOException("AI service did not become healthy "
                        + "within " + settings.embedded()
                        .startupTimeoutSeconds() + " seconds");
            }
            if (shuttingDown.get()) {
                if (process == child) process = null;
                stopProcess(child, Duration.ofSeconds(
                        settings.embedded().shutdownTimeoutSeconds()));
                return;
            }
            restartAttempt = attempt;
            readyAt = Instant.now();
            lastStartupMillis = Duration.ofNanos(
                    System.nanoTime() - startedNanos).toMillis();
            snapshot.set(new Snapshot(true,
                    ApiScopeProperties.AiService.Mode.EMBEDDED,
                    State.READY, baseUri, token, null));
            log.info("[APIScope] Embedded AI service ready on loopback "
                    + "port {} (Python {}, bundle {}, startup {} ms).",
                    port, interpreter.get().version(),
                    extracted.cacheHit() ? "cache hit" : "extracted",
                    lastStartupMillis);
            monitor(child, attempt);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            if (!shuttingDown.get()) {
                // A failed start consumes restart budget exactly like
                // a crashed child; rescheduling the same attempt
                // would loop forever.
                scheduleRestart(attempt + 1, "startup interrupted");
            }
        } catch (Exception ex) {
            if (!shuttingDown.get()) {
                log.warn("[APIScope] Embedded AI service start failed ({}): {}",
                        ex.getClass().getSimpleName(),
                        safeMessage(ex));
                scheduleRestart(attempt + 1, safeMessage(ex));
            }
        }
    }

    private boolean awaitHealthy(Process child, URI baseUri, String token)
            throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(
                settings.embedded().startupTimeoutSeconds()).toNanos();
        long pollMillis = settings.embedded().healthPollInitialMillis();
        while (System.nanoTime() < deadline && !shuttingDown.get()) {
            if (!child.isAlive()) return false;
            if (healthProbe.healthy(baseUri, token,
                    Duration.ofSeconds(settings.embedded()
                            .healthProbeTimeoutSeconds()))
                    && child.isAlive()) {
                // The probe is authenticated with the per-launch
                // token, and the child must still be alive: a stale
                // or impostor process squatting on the port can
                // answer /ready but cannot prove the token.
                return true;
            }
            Thread.sleep(pollMillis);
            pollMillis = Math.min(settings.embedded().healthPollMaxMillis(),
                    Math.max(pollMillis + 1, pollMillis * 2));
        }
        return false;
    }

    private void monitor(Process child, int attempt) {
        Thread.ofVirtual().name("apiscope-embedded-ai-monitor").start(() -> {
            try {
                int exit = child.waitFor();
                if (!shuttingDown.get() && process == child) {
                    process = null;
                    log.warn("[APIScope] Embedded AI service exited "
                            + "(code {}).", exit);
                    // A child that stayed up for the stable period
                    // earns a fresh restart budget; one that crashes
                    // immediately keeps consuming it.
                    Instant ready = readyAt;
                    boolean stable = ready != null && !Instant.now()
                            .isBefore(ready.plusSeconds(settings.embedded()
                                    .restartStableResetSeconds()));
                    scheduleRestart(stable ? 0 : attempt + 1,
                            "process exited");
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private void scheduleRestart(int nextAttempt, String reason) {
        if (shuttingDown.get()) return;
        int max = settings.embedded().restartMaxAttempts();
        if (nextAttempt > max) {
            unavailable("The embedded APIScope AI service could not start "
                    + "after " + (max + 1) + " attempt(s). Check Python "
                    + "3.11+ is installed and the app logs, or use "
                    + "apiscope.ai-service.mode=external. Explorer, API "
                    + "Testing, Flow and graphs still work.");
            return;
        }
        restartAttempt = nextAttempt;
        snapshot.set(new Snapshot(true,
                ApiScopeProperties.AiService.Mode.EMBEDDED,
                State.STARTING, null, null,
                "The embedded AI service is restarting automatically."));
        long delay = restartDelayMillis(nextAttempt, settings.embedded());
        log.info("[APIScope] Restarting embedded AI service in {} ms "
                + "(attempt {} of {}, reason: {}).", delay,
                nextAttempt + 1, max + 1, reason);
        try {
            executor.schedule(() -> startAttempt(nextAttempt), delay,
                    TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException ex) {
            if (!shuttingDown.get()) {
                unavailable("The embedded APIScope AI service could not "
                        + "restart. Explorer, API Testing, Flow and "
                        + "graphs still work.");
            }
        }
    }

    static long restartDelayMillis(int attempt,
                                   ApiScopeProperties.AiService.Embedded embedded) {
        long delaySeconds = embedded.restartInitialDelaySeconds();
        for (int i = 1; i < attempt
                && delaySeconds < embedded.restartMaxDelaySeconds(); i++) {
            delaySeconds = Math.min(embedded.restartMaxDelaySeconds(),
                    Math.max(1, delaySeconds * 2));
        }
        long baseMillis = Math.min(embedded.restartMaxDelaySeconds(),
                delaySeconds) * 1000L;
        long jitter = baseMillis == 0 ? 0
                : ThreadLocalRandom.current().nextLong(baseMillis / 4 + 1);
        return baseMillis + jitter;
    }

    private void unavailable(String message) {
        synchronized (lifecycleLock) {
            startInProgress = false;
            unavailableAt = Instant.now();
        }
        snapshot.set(new Snapshot(true,
                ApiScopeProperties.AiService.Mode.EMBEDDED,
                State.UNAVAILABLE, null, null, message));
    }

    private Map<String, String> childEnvironment(int port, String token,
                                                 Path dataDir) {
        // Allowlisted host environment only (see ChildEnvironment):
        // unrelated host secrets never reach the child. Launch values
        // below always win over anything inherited.
        Map<String, String> overrides = new java.util.HashMap<>();
        overrides.put("APISCOPE_AI_HOST", "127.0.0.1");
        overrides.put("APISCOPE_AI_PORT", Integer.toString(port));
        overrides.put("APISCOPE_AI_TOKEN", token);
        overrides.put("APISCOPE_SQLITE_VEC_PATH",
                dataDir.resolve("apiscope-index.db").toString());
        overrides.put("APISCOPE_PARENT_PID",
                Long.toString(ProcessHandle.current().pid()));
        overrides.put("APISCOPE_PARENT_POLL_SECONDS", "2");
        overrides.put("PYTHONUNBUFFERED", "1");
        overrides.put("PYTHONDONTWRITEBYTECODE", "1");
        return ChildEnvironment.forService(System.getenv(), overrides);
    }

    private Path instanceDataDir(Path cacheRoot) {
        String identity = System.getProperty("user.dir", "")
                + "|" + System.getProperty("sun.java.command", "");
        String id = EmbeddedBundleExtractor.sha256(
                identity.getBytes(StandardCharsets.UTF_8)).substring(0, 16);
        return cacheRoot.resolve("instances").resolve(id);
    }

    private void pumpLogs(Process child, String token) {
        var embedded = settings.embedded();
        ChildLogPump.pump(child.getInputStream(), token, false,
                embedded.maxLogLineLength(),
                embedded.maxLogLinesPerSecond());
        ChildLogPump.pump(child.getErrorStream(), token, true,
                embedded.maxLogLineLength(),
                embedded.maxLogLinesPerSecond());
    }

    @PreDestroy
    public void shutdown() {
        if (!shuttingDown.compareAndSet(false, true)) return;
        Thread hook;
        synchronized (lifecycleLock) {
            hook = shutdownHook;
            shutdownHook = null;
            startInProgress = false;
        }
        if (hook != null && Thread.currentThread() != hook) {
            try {
                Runtime.getRuntime().removeShutdownHook(hook);
            } catch (IllegalStateException ignored) {
                // JVM shutdown already in progress; the hook running
                // shutdown() again is a no-op via shuttingDown.
            }
        }
        executor.shutdownNow();
        Process child = process;
        process = null;
        if (child != null) {
            stopProcess(child, Duration.ofSeconds(
                    settings.embedded().shutdownTimeoutSeconds()));
        }
    }

    private void stopProcess(Process child, Duration timeout) {
        ProcessTrees.destroyTree(child, timeout);
    }

    private static Process launchProcess(List<String> command,
                                         Map<String, String> environment,
                                         Path workingDirectory)
            throws IOException {
        ProcessBuilder builder = new ProcessBuilder(command);
        // Exact environment, never the host's wholesale: callers pass
        // an allowlisted map (ChildEnvironment).
        builder.environment().clear();
        builder.environment().putAll(environment);
        if (workingDirectory != null) {
            builder.directory(workingDirectory.toFile());
        }
        return builder.start();
    }

    /** Shared probe client; never through a JVM-wide proxy. */
    private static final HttpClient PROBE_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .proxy(HttpClient.Builder.NO_PROXY)
            .build();

    /**
     * Readiness plus token proof: {@code /ready} alone is
     * unauthenticated, so anything squatting on the port could pass
     * it and be adopted (receiving documents and forwarded keys).
     * The authenticated index endpoint only answers 200 to a process
     * holding this launch's random token.
     */
    static boolean probeHealth(URI baseUri, String token,
                                       Duration timeout) {
        return probeHealth(baseUri, token, timeout,
                EmbeddedAiServiceManager::probe);
    }

    /** Probe composition seam for tests (no socket needed). */
    interface ProbeFn {
        boolean probe(URI uri, String token, Duration timeout);
    }

    static boolean probeHealth(URI baseUri, String token,
                               Duration timeout, ProbeFn probeFn) {
        return probeFn.probe(baseUri.resolve("/ready"), null, timeout)
                && probeFn.probe(baseUri.resolve("/internal/v1/index"),
                        token, timeout);
    }

    private static boolean probe(URI uri, String token, Duration timeout) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(uri)
                    .timeout(timeout)
                    .header("Accept", "application/json")
                    .GET();
            if (token != null) {
                // Same header AiServiceClient sends; literal here to
                // avoid a package cycle.
                builder.header("X-APIScope-AI-Token", token);
            }
            return PROBE_CLIENT.send(builder.build(),
                    HttpResponse.BodyHandlers.discarding())
                    .statusCode() == 200;
        } catch (IOException ex) {
            return false;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 50,
                InetAddress.getByName("127.0.0.1"))) {
            return socket.getLocalPort();
        }
    }

    private static String randomToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String safeMessage(Exception ex) {
        String message = ex.getMessage();
        return message == null || message.isBlank()
                ? ex.getClass().getSimpleName()
                : SecretRedactor.redact(message, null, 500);
    }
}
