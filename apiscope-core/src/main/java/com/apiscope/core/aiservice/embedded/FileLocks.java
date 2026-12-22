package com.apiscope.core.aiservice.embedded;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.time.Duration;

/**
 * Bounded file-lock acquisition for the shared extraction/venv cache.
 * A plain {@code channel.lock()} can wait forever behind a wedged
 * peer process; {@code tryLock} with a deadline turns that into a
 * plain-English failure the restart budget can act on. A lock held by
 * another thread of this same JVM raises
 * {@link OverlappingFileLockException} instead of returning null —
 * that is contention too, so it waits the same way.
 */
final class FileLocks {

    private FileLocks() {
    }

    static FileLock acquire(FileChannel channel, Duration timeout,
                            String description)
            throws IOException, InterruptedException {
        long deadline = System.nanoTime()
                + Math.max(0, timeout.toNanos());
        while (true) {
            try {
                FileLock lock = channel.tryLock();
                if (lock != null) return lock;
            } catch (OverlappingFileLockException contended) {
                // Held by this JVM; wait like any other contention.
            }
            if (System.nanoTime() >= deadline) {
                throw new IOException("Timed out waiting to " + description
                        + " because another APIScope instance is using "
                        + "the same cache. It will be retried "
                        + "automatically.");
            }
            Thread.sleep(50);
        }
    }
}
