package com.apiscope.core.aiservice.embedded;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.function.LongSupplier;

/**
 * Forwards embedded-child output to the host log with three bounds a
 * plain {@code readLine()} loop does not have: a line is never
 * buffered past the configured length (the rest of an over-long line
 * is discarded, not accumulated), secrets are redacted before
 * logging, and the rate is capped so a child spewing output cannot
 * flood the host log — excess lines are dropped and counted, with
 * one summary line per window.
 */
final class ChildLogPump {

    private static final Logger log =
            LoggerFactory.getLogger("com.apiscope.core.aiservice.embedded."
                    + "EmbeddedAiServiceManager");

    private ChildLogPump() {
    }

    static void pump(InputStream stream, String token, boolean error,
                     int maxLineLength, int maxLinesPerSecond) {
        Thread.ofVirtual().name("apiscope-embedded-ai-log").start(() -> {
            RateLimiter limiter = new RateLimiter(maxLinesPerSecond,
                    System::currentTimeMillis);
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = readBoundedLine(reader,
                        maxLineLength)) != null) {
                    long dropped = limiter.tryAcquire();
                    if (dropped < 0) continue;
                    if (dropped > 0) {
                        log.warn("[APIScope AI] ({} log line(s) dropped "
                                + "to limit log volume)", dropped);
                    }
                    String safe = SecretRedactor.redact(line, token,
                            maxLineLength);
                    if (error) {
                        log.warn("[APIScope AI] {}", safe);
                    } else {
                        log.info("[APIScope AI] {}", safe);
                    }
                }
            } catch (IOException ignored) {
                // Child exited; the monitor thread reports the exit.
            }
        });
    }

    /**
     * One line, at most {@code maxLength} characters kept; any excess
     * up to the newline is read and discarded. Null at end of stream
     * with nothing read.
     */
    static String readBoundedLine(Reader reader, int maxLength)
            throws IOException {
        StringBuilder line = new StringBuilder();
        boolean truncated = false;
        int ch;
        while ((ch = reader.read()) != -1) {
            if (ch == '\n') {
                return finish(line, truncated);
            }
            if (ch == '\r') continue;
            if (line.length() < maxLength) {
                line.append((char) ch);
            } else {
                truncated = true;
            }
        }
        return line.isEmpty() && !truncated ? null
                : finish(line, truncated);
    }

    private static String finish(StringBuilder line, boolean truncated) {
        return truncated ? line + "…[truncated]" : line.toString();
    }

    /**
     * Fixed-window limiter: {@code tryAcquire} returns -1 when the
     * line must be dropped, otherwise the number of lines dropped in
     * the previous window (to summarise once), or 0.
     */
    static final class RateLimiter {
        private final int maxPerSecond;
        private final LongSupplier clockMs;
        private long windowStartMs = Long.MIN_VALUE;
        private int inWindow;
        private long droppedInWindow;

        RateLimiter(int maxPerSecond, LongSupplier clockMs) {
            this.maxPerSecond = Math.max(1, maxPerSecond);
            this.clockMs = clockMs;
        }

        synchronized long tryAcquire() {
            long now = clockMs.getAsLong();
            if (windowStartMs == Long.MIN_VALUE
                    || now - windowStartMs >= 1000) {
                long dropped = droppedInWindow;
                windowStartMs = now;
                inWindow = 1;
                droppedInWindow = 0;
                return dropped;
            }
            if (inWindow >= maxPerSecond) {
                droppedInWindow++;
                return -1;
            }
            inWindow++;
            return 0;
        }
    }
}
