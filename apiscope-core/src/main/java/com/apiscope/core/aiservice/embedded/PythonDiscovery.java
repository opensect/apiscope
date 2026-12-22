package com.apiscope.core.aiservice.embedded;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds a Python 3.11+ interpreter. Depends only on a command-runner
 * seam so discovery/version parsing are unit-testable without Python.
 */
final class PythonDiscovery {

    interface CommandRunner {
        Result run(List<String> command, Duration timeout)
                throws IOException, InterruptedException;
    }

    record Result(int exitCode, String output) {}

    record Interpreter(List<String> command, String version) {
        List<String> commandWith(String... args) {
            List<String> command = new ArrayList<>(this.command);
            command.addAll(List.of(args));
            return List.copyOf(command);
        }
    }

    private static final Pattern VERSION =
            Pattern.compile("(\\d+)\\.(\\d+)(?:\\.(\\d+))?");
    private static final String VERSION_SCRIPT =
            "import sys; print('%d.%d.%d' % sys.version_info[:3])";

    private final CommandRunner runner;
    private final boolean windows;

    PythonDiscovery() {
        this(PythonDiscovery::runProcess,
                System.getProperty("os.name", "").toLowerCase()
                        .contains("win"));
    }

    PythonDiscovery(CommandRunner runner, boolean windows) {
        this.runner = runner;
        this.windows = windows;
    }

    Optional<Interpreter> discover(String configuredExecutable) {
        for (List<String> candidate : candidates(configuredExecutable)) {
            Optional<Interpreter> found = probe(candidate);
            if (found.isPresent()) return found;
        }
        return Optional.empty();
    }

    List<List<String>> candidates(String configuredExecutable) {
        if (configuredExecutable != null && !configuredExecutable.isBlank()) {
            return List.of(List.of(configuredExecutable.trim()));
        }
        if (windows) {
            return List.of(List.of("py", "-3"), List.of("python"),
                    List.of("python3"));
        }
        return List.of(List.of("python3"), List.of("python"));
    }

    private Optional<Interpreter> probe(List<String> candidate) {
        List<String> command = new ArrayList<>(candidate);
        command.addAll(List.of("-I", "-c", VERSION_SCRIPT));
        try {
            Result result = runner.run(command, Duration.ofSeconds(5));
            if (result.exitCode() != 0) return Optional.empty();
            return parseVersion(result.output())
                    .filter(PythonDiscovery::supported)
                    .map(version -> new Interpreter(candidate, version));
        } catch (IOException ex) {
            return Optional.empty();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }

    static Optional<String> parseVersion(String output) {
        if (output == null) return Optional.empty();
        Matcher matcher = VERSION.matcher(output);
        if (!matcher.find()) return Optional.empty();
        String patch = matcher.group(3) == null ? "0" : matcher.group(3);
        return Optional.of(matcher.group(1) + "." + matcher.group(2)
                + "." + patch);
    }

    static boolean supported(String version) {
        String[] parts = version.split("\\.");
        int major = Integer.parseInt(parts[0]);
        int minor = Integer.parseInt(parts[1]);
        return major > 3 || (major == 3 && minor >= 11);
    }

    static Result runProcess(List<String> command, Duration timeout)
            throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(command)
                .redirectErrorStream(true);
        // Minimal environment: discovery needs PATH/OS basics only.
        builder.environment().clear();
        builder.environment().putAll(
                ChildEnvironment.forPip(System.getenv()));
        Process process = builder.start();
        // Drain concurrently with a cap: reading only after waitFor
        // deadlocks when the child fills the pipe buffer.
        var output = EmbeddedVenvPreparer.captureCapped(
                process.getInputStream(), 8192);
        boolean finished;
        try {
            finished = process.waitFor(timeout.toMillis(),
                    TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            ProcessTrees.destroyTreeForcibly(process);
            throw ex;
        }
        if (!finished) {
            ProcessTrees.destroyTreeForcibly(process);
            return new Result(-1, "");
        }
        return new Result(process.exitValue(), output.join());
    }
}

