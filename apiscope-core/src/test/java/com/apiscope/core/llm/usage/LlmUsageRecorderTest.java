package com.apiscope.core.llm.usage;

import com.apiscope.core.config.ApiScopeProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Usage counters: token honesty (unreported stays unavailable), error
 * counting, bounded entries with overflow folding, and reset.
 */
class LlmUsageRecorderTest {

    private static LlmUsageRecorder recorder(int maxEntries) {
        ApiScopeProperties.Llm llm = new ApiScopeProperties.Llm(
                null, null, null, null, null, null, null, null,
                10, 100, true, maxEntries);
        return new LlmUsageRecorder(new ApiScopeProperties(true, 5, null,
                "./store.json",
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of()), null, llm));
    }

    @Test
    @DisplayName("reported tokens sum; unreported calls keep tokens unavailable")
    void tokenHonesty() {
        LlmUsageRecorder recorder = recorder(100);
        recorder.recordSuccess("gemini", "gemini-4-hydrogen", "chat",
                new LlmUsageRecorder.Tokens(100L, 50L, 150L));
        recorder.recordSuccess("gemini", "gemini-4-hydrogen", "chat", null);
        recorder.recordError("gemini", "gemini-4-hydrogen", "chat");
        recorder.recordSuccess("ollama", "nomic-embed-text", "embedding", null);

        var entries = recorder.snapshot().entries();
        assertThat(entries).hasSize(2);
        var chat = entries.stream()
                .filter(e -> e.capability().equals("chat")).findFirst().orElseThrow();
        assertThat(chat.requests()).isEqualTo(3);
        assertThat(chat.successes()).isEqualTo(2);
        assertThat(chat.errors()).isEqualTo(1);
        assertThat(chat.tokenReports()).isEqualTo(1);
        assertThat(chat.promptTokens()).isEqualTo(100);
        assertThat(chat.completionTokens()).isEqualTo(50);
        assertThat(chat.totalTokens()).isEqualTo(150);
        assertThat(chat.lastUsedAt()).isNotNull();

        var embedding = entries.stream()
                .filter(e -> e.capability().equals("embedding"))
                .findFirst().orElseThrow();
        assertThat(embedding.requests()).isEqualTo(1);
        assertThat(embedding.tokenReports()).isZero();
        assertThat(embedding.promptTokens()).isNull();
        assertThat(embedding.totalTokens()).isNull();
    }

    @Test
    @DisplayName("entries are capped; new combinations fold into other")
    void capFoldsOverflow() {
        LlmUsageRecorder recorder = recorder(2);
        recorder.recordSuccess("gemini", "model-a", "chat", null);
        recorder.recordSuccess("gemini", "model-b", "chat", null);
        recorder.recordSuccess("gemini", "model-c", "chat", null);
        recorder.recordSuccess("openai", "model-d", "chat", null);

        var entries = recorder.snapshot().entries();
        assertThat(entries).hasSize(3); // a, b, other
        var other = entries.stream()
                .filter(e -> e.provider().equals("other")).findFirst().orElseThrow();
        assertThat(other.requests()).isEqualTo(2);
    }

    @Test
    @DisplayName("reset clears counters and restarts the since timestamp")
    void resetClears() {
        LlmUsageRecorder recorder = recorder(100);
        recorder.recordSuccess("gemini", "m", "chat", null);
        String sinceBefore = recorder.snapshot().since();

        recorder.reset();

        assertThat(recorder.snapshot().entries()).isEmpty();
        assertThat(recorder.snapshot().since()).isNotNull();
        assertThat(sinceBefore).isNotNull();
    }

    @Test
    @DisplayName("blank labels become unknown instead of null keys")
    void blankLabels() {
        LlmUsageRecorder recorder = recorder(100);
        recorder.recordSuccess(null, " ", "chat", null);

        var entry = recorder.snapshot().entries().get(0);
        assertThat(entry.provider()).isEqualTo("unknown");
        assertThat(entry.model()).isEqualTo("unknown");
    }
}
