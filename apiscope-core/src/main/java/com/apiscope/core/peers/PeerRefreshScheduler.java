package com.apiscope.core.peers;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Daemon scheduler for peer refresh: the first fetch runs asynchronously
 * so a down or slow peer never blocks boot, then refresh repeats with a
 * fixed delay when {@code apiscope.index.peer-refresh-seconds} is
 * positive (0 disables periodic refresh; the startup fetch still runs).
 */
final class PeerRefreshScheduler {

    private static final Logger log =
            LoggerFactory.getLogger(PeerRefreshScheduler.class);

    private final AtomicBoolean periodicStarted = new AtomicBoolean(false);
    private volatile ScheduledExecutorService executor;

    /** Queues an immediate refresh and arms periodic refresh once. */
    void start(Runnable refresh, int refreshSeconds) {
        ScheduledExecutorService scheduler = executor();
        try {
            scheduler.execute(refresh);
        } catch (RejectedExecutionException ex) {
            log.warn("[APIScope] Peer refresh could not start; "
                    + "local endpoints are still available.");
            return;
        }
        if (refreshSeconds > 0
                && periodicStarted.compareAndSet(false, true)) {
            scheduler.scheduleWithFixedDelay(refresh,
                    refreshSeconds, refreshSeconds, TimeUnit.SECONDS);
        }
    }

    void shutdown() {
        ScheduledExecutorService current = executor;
        if (current != null) current.shutdownNow();
    }

    private ScheduledExecutorService executor() {
        ScheduledExecutorService current = executor;
        if (current == null) {
            synchronized (this) {
                current = executor;
                if (current == null) {
                    current = Executors.newSingleThreadScheduledExecutor(task -> {
                        Thread thread = new Thread(task, "apiscope-peer-refresh");
                        thread.setDaemon(true);
                        return thread;
                    });
                    executor = current;
                }
            }
        }
        return current;
    }
}
