package com.apiscope.flow.autoconfigure;

import com.apiscope.flow.guard.MutatingAccessGuard;
import com.apiscope.flow.testing.ApiTestingController;
import com.apiscope.flow.testing.DefaultTestingExecutor;
import com.apiscope.flow.testing.TestingExecutor;
import com.apiscope.flow.url.FlowUrlBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.time.Duration;

/**
 * API Testing execute endpoint. Lives in the flow module because it reuses
 * the Flow Tracer's SSRF-safe URL building and loopback guard, but it is
 * registered independently of {@code apiscope.flow.enabled}: testing an
 * endpoint must not require turning on execution tracing. It follows the
 * main {@code apiscope.enabled} switch instead.
 *
 * <p>The executor's {@link RestClient} and {@link FlowUrlBuilder} are built
 * here and deliberately not exposed as beans, so enabling the Flow Tracer
 * as well cannot create ambiguous {@code RestClient}/{@code FlowUrlBuilder}
 * beans for the tracer's own injection points. Redirects are not followed:
 * a 3xx is returned to the UI as the result, never chased into another
 * address.</p>
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(prefix = "apiscope", name = "enabled",
        havingValue = "true", matchIfMissing = true)
public class ApiTestingAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(value = TestingExecutor.class, name = "testingExecutor")
    public TestingExecutor testingExecutor(
            Environment environment,
            @Value("${apiscope.testing.connect-timeout-seconds:5}") long connectTimeoutSeconds,
            @Value("${apiscope.testing.read-timeout-seconds:30}") long readTimeoutSeconds,
            @Value("${apiscope.testing.max-request-body-chars:100000}") int maxRequestBodyChars,
            @Value("${apiscope.testing.max-response-kb:256}") int maxResponseKb,
            @Value("${apiscope.testing.execution-timeout-seconds:60}") long executionTimeoutSeconds) {
        SimpleClientHttpRequestFactory requestFactory =
                new SimpleClientHttpRequestFactory() {
                    @Override
                    protected void prepareConnection(HttpURLConnection connection,
                                                     String httpMethod) throws IOException {
                        super.prepareConnection(connection, httpMethod);
                        connection.setInstanceFollowRedirects(false);
                    }
                };
        // Clamp operator values: negative/overflow settings must never
        // produce a broken or unbounded client in the host app.
        requestFactory.setConnectTimeout(Duration.ofSeconds(
                clamp(connectTimeoutSeconds, 1, 30)));
        requestFactory.setReadTimeout(Duration.ofSeconds(
                clamp(readTimeoutSeconds, 1, 300)));
        RestClient restClient = RestClient.builder()
                .requestFactory(requestFactory)
                .build();
        return new DefaultTestingExecutor(restClient, new FlowUrlBuilder(environment),
                (int) clamp(maxRequestBodyChars, 1_000, 1_000_000),
                (int) clamp(maxResponseKb, 1, 8192) * 1024,
                clamp(executionTimeoutSeconds, 1, 300) * 1000L);
    }

    @Bean
    @ConditionalOnMissingBean(value = ApiTestingController.class,
            name = "apiTestingController")
    public ApiTestingController apiTestingController(
            TestingExecutor testingExecutor, Environment environment) {
        // Defence-in-depth: execute stays protected (loopback / admin token /
        // login, or the allow-remote-access opt-out) even without the core
        // module's central protection interceptor.
        return new ApiTestingController(testingExecutor,
                MutatingAccessGuard.fromEnvironment(environment, "API testing"));
    }

    static long clamp(long value, long min, long max) {
        return Math.max(min, Math.min(max, value));
    }
}
