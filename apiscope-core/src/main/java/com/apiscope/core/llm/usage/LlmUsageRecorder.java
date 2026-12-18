package com.apiscope.core.llm.usage;

import com.apiscope.core.config.ApiScopeProperties;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * In-memory LLM usage counters, per provider + model + capability
 * ({@code chat} / {@code embedding}): request, success and error counts,
 * token totals <b>only where the provider reported them</b>, and the
 * last-used time. Counters only — no prompts, responses, keys, or other
 * content is ever stored.
 *
 * <p>Token honesty: a call whose provider response carried no usage
 * numbers increments requests but not the token totals, and
 * {@code tokenReports} counts how many calls did report tokens, so the
 * UI can say "tokens unavailable" instead of inventing numbers.</p>
 *
 * <p>Bounded memory: at most {@code apiscope.llm.usage-max-entries}
 * provider/model/capability combinations are tracked; once full, new
 * combinations fold into a single {@code other} entry per capability
 * instead of growing without limit. Everything resets on restart, or
 * via the protected reset endpoint.</p>
 */
@Component
public class LlmUsageRecorder {

    /** Token counts reported by a provider for one call; any field may be null. */
    public record Tokens(Long prompt, Long completion, Long total) {
        public boolean anyReported() {
            return prompt != null || completion != null || total != null;
        }
    }

    /** One tracked combination, as returned by the usage endpoint. */
    public record Entry(String provider, String model, String capability,
                        long requests, long successes, long errors,
                        long tokenReports,
                        Long promptTokens, Long completionTokens, Long totalTokens,
                        String lastUsedAt) {
    }

    /** Full usage snapshot: when counting started plus every entry. */
    public record Snapshot(String since, List<Entry> entries) {
    }

    private record Key(String provider, String model, String capability) {
    }

    private static final class Counters {
        final AtomicLong requests = new AtomicLong();
        final AtomicLong successes = new AtomicLong();
        final AtomicLong errors = new AtomicLong();
        final AtomicLong tokenReports = new AtomicLong();
        final AtomicLong promptTokens = new AtomicLong();
        final AtomicLong completionTokens = new AtomicLong();
        final AtomicLong totalTokens = new AtomicLong();
        final AtomicReference<Instant> lastUsedAt = new AtomicReference<>();
    }

    private final int maxEntries;
    private final ConcurrentHashMap<Key, Counters> counters = new ConcurrentHashMap<>();
    private final AtomicReference<Instant> since = new AtomicReference<>(Instant.now());

    public LlmUsageRecorder(ApiScopeProperties properties) {
        int configured = properties == null || properties.llm() == null
                ? 100 : properties.llm().usageMaxEntries();
        this.maxEntries = Math.max(1, configured);
    }

    /** Records one successful call; {@code tokens} may be null/unreported. */
    public void recordSuccess(String provider, String model, String capability,
                              Tokens tokens) {
        Counters entry = entry(provider, model, capability);
        entry.requests.incrementAndGet();
        entry.successes.incrementAndGet();
        if (tokens != null && tokens.anyReported()) {
            entry.tokenReports.incrementAndGet();
            if (tokens.prompt() != null) entry.promptTokens.addAndGet(tokens.prompt());
            if (tokens.completion() != null) {
                entry.completionTokens.addAndGet(tokens.completion());
            }
            if (tokens.total() != null) entry.totalTokens.addAndGet(tokens.total());
        }
        entry.lastUsedAt.set(Instant.now());
    }

    /** Records one failed call (no token numbers are ever assumed). */
    public void recordError(String provider, String model, String capability) {
        Counters entry = entry(provider, model, capability);
        entry.requests.incrementAndGet();
        entry.errors.incrementAndGet();
        entry.lastUsedAt.set(Instant.now());
    }

    /** Point-in-time snapshot, busiest first. */
    public Snapshot snapshot() {
        List<Entry> entries = counters.entrySet().stream()
                .map(e -> toEntry(e.getKey(), e.getValue()))
                .sorted(Comparator.comparingLong(Entry::requests).reversed()
                        .thenComparing(Entry::provider)
                        .thenComparing(Entry::model)
                        .thenComparing(Entry::capability))
                .toList();
        return new Snapshot(since.get().toString(), entries);
    }

    /** Clears all counters and restarts the since timestamp. */
    public void reset() {
        counters.clear();
        since.set(Instant.now());
    }

    private Counters entry(String provider, String model, String capability) {
        Key key = new Key(label(provider), label(model), label(capability));
        Counters existing = counters.get(key);
        if (existing != null) return existing;
        if (counters.size() >= maxEntries) {
            // Bounded: fold new combinations into one overflow entry per
            // capability rather than tracking unbounded model names.
            key = new Key("other", "other", key.capability());
        }
        return counters.computeIfAbsent(key, k -> new Counters());
    }

    private static Entry toEntry(Key key, Counters counters) {
        boolean reported = counters.tokenReports.get() > 0;
        Instant lastUsed = counters.lastUsedAt.get();
        return new Entry(key.provider(), key.model(), key.capability(),
                counters.requests.get(), counters.successes.get(),
                counters.errors.get(), counters.tokenReports.get(),
                reported ? counters.promptTokens.get() : null,
                reported ? counters.completionTokens.get() : null,
                reported ? counters.totalTokens.get() : null,
                lastUsed == null ? null : lastUsed.toString());
    }

    private static String label(String value) {
        return value == null || value.isBlank() ? "unknown" : value.trim();
    }
}
