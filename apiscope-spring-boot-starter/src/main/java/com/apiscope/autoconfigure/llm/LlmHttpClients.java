package com.apiscope.autoconfigure.llm;

import org.springframework.core.env.Environment;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.client.reactive.JdkClientHttpConnector;
import org.springframework.util.ClassUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * HTTP clients with explicit timeouts for the LLM providers APIScope
 * constructs itself (OpenAI-compatible and Ollama). Without these, a
 * hung provider could block a chat/embedding call forever.
 *
 * <p>Read timeout: {@code apiscope.llm.timeout-seconds} (default
 * {@value #DEFAULT_TIMEOUT_SECONDS}, clamped to
 * [{@value #MIN_TIMEOUT_SECONDS}, {@value #MAX_TIMEOUT_SECONDS}]).
 * Connect timeout is the smaller of 10 s and the read timeout. Both
 * the blocking {@link RestClient} (chat/embeddings) and the streaming
 * {@link WebClient} are configured; the WebClient builder is only
 * touched when WebFlux is actually on the classpath.</p>
 */
final class LlmHttpClients {

    static final int DEFAULT_TIMEOUT_SECONDS = 180;
    static final int MIN_TIMEOUT_SECONDS = 1;
    static final int MAX_TIMEOUT_SECONDS = 600;
    private static final int MAX_CONNECT_TIMEOUT_SECONDS = 10;

    private LlmHttpClients() {}

    static int timeoutSeconds(Environment environment) {
        Integer configured = environment == null ? null
                : environment.getProperty("apiscope.llm.timeout-seconds",
                        Integer.class);
        int value = configured == null
                ? DEFAULT_TIMEOUT_SECONDS : configured;
        return Math.max(MIN_TIMEOUT_SECONDS,
                Math.min(MAX_TIMEOUT_SECONDS, value));
    }

    static RestClient.Builder restClientBuilder(Environment environment) {
        int timeout = timeoutSeconds(environment);
        SimpleClientHttpRequestFactory factory =
                new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(
                Math.min(MAX_CONNECT_TIMEOUT_SECONDS, timeout)));
        factory.setReadTimeout(Duration.ofSeconds(timeout));
        return RestClient.builder().requestFactory(factory);
    }

    static boolean webClientPresent() {
        return ClassUtils.isPresent(
                "org.springframework.web.reactive.function.client.WebClient",
                LlmHttpClients.class.getClassLoader());
    }

    /** Only call when {@link #webClientPresent()} is true. */
    static WebClient.Builder webClientBuilder(Environment environment) {
        int timeout = timeoutSeconds(environment);
        JdkClientHttpConnector connector = new JdkClientHttpConnector(
                HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(Math.min(
                                MAX_CONNECT_TIMEOUT_SECONDS, timeout)))
                        .build());
        connector.setReadTimeout(Duration.ofSeconds(timeout));
        return WebClient.builder().clientConnector(connector);
    }
}
