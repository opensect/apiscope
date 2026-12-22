package com.apiscope.core.aiservice.embedded;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Stops a child process and everything it spawned. Destroying only
 * the direct child can leave grandchildren behind (pip build
 * subprocesses, venv helpers) holding files and ports after APIScope
 * has given up on them.
 */
final class ProcessTrees {

    private ProcessTrees() {
    }

    /**
     * Graceful destroy of the whole tree, escalating to forcible
     * after {@code grace}. Never throws; an interrupt while waiting
     * escalates immediately and restores the interrupt flag.
     */
    static void destroyTree(Process process, Duration grace) {
        if (process == null) return;
        List<ProcessHandle> descendants = descendants(process);
        descendants.forEach(ProcessHandle::destroy);
        process.destroy();
        try {
            if (!process.waitFor(Math.max(0, grace.toMillis()),
                    TimeUnit.MILLISECONDS)) {
                destroyForcibly(process, descendants);
                process.waitFor(5, TimeUnit.SECONDS);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            destroyForcibly(process, descendants);
        }
    }

    /** Immediate forcible destroy of the whole tree; never throws. */
    static void destroyTreeForcibly(Process process) {
        if (process == null) return;
        destroyForcibly(process, descendants(process));
    }

    private static List<ProcessHandle> descendants(Process process) {
        try {
            return process.descendants().toList();
        } catch (RuntimeException ex) {
            return List.of();
        }
    }

    private static void destroyForcibly(Process process,
                                        List<ProcessHandle> descendants) {
        descendants.forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }
}
