package com.apiscope.autoconfigure.llm;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

class LlmHttpClientsTest {

    @Test
    void timeoutDefaultsAndClamps() {
        assertThat(LlmHttpClients.timeoutSeconds(null))
                .isEqualTo(LlmHttpClients.DEFAULT_TIMEOUT_SECONDS);
        assertThat(LlmHttpClients.timeoutSeconds(new MockEnvironment()
                .withProperty("apiscope.llm.timeout-seconds", "30")))
                .isEqualTo(30);
        assertThat(LlmHttpClients.timeoutSeconds(new MockEnvironment()
                .withProperty("apiscope.llm.timeout-seconds", "-5")))
                .isEqualTo(LlmHttpClients.MIN_TIMEOUT_SECONDS);
        assertThat(LlmHttpClients.timeoutSeconds(new MockEnvironment()
                .withProperty("apiscope.llm.timeout-seconds", "99999")))
                .isEqualTo(LlmHttpClients.MAX_TIMEOUT_SECONDS);
        assertThat(LlmHttpClients.restClientBuilder(null)).isNotNull();
    }

    @Test
    void logSanitizerStripsUserinfoQueryAndControlChars() {
        assertThat(LogSanitizer.baseUrl(
                "https://user:pass@ollama.example.com:11434/api?key=secret#x"))
                .isEqualTo("https://ollama.example.com:11434/api");
        assertThat(LogSanitizer.baseUrl("http://localhost:11434"))
                .isEqualTo("http://localhost:11434");
        assertThat(LogSanitizer.model("llama3.2\nFAKE LOG LINE"))
                .doesNotContain("\n");
    }
}
