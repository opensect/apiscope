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
    @ConditionalOnMissingBean
    public TestingExecutor testingExecutor(
            Environment environment,
            @Value("${apiscope.testing.connect-timeout-seconds:5}") long connectTimeoutSeconds,
            @Value("${apiscope.testing.read-timeout-seconds:30}") long readTimeoutSeconds,
            @Value("${apiscope.testing.max-request-body-chars:100000}") int maxRequestBodyChars,
            @Value("${apiscope.testing.max-response-kb:256}") int maxResponseKb) {
        SimpleClientHttpRequestFactory requestFactory =
                new SimpleClientHttpRequestFactory() {
                    @Override
                    protected void prepareConnection(HttpURLConnection connection,
                                                     String httpMethod) throws IOException {
                        super.prepareConnection(connection, httpMethod);
                        connection.setInstanceFollowRedirects(false);
                    }
                };
        requestFactory.setConnectTimeout(Duration.ofSeconds(connectTimeoutSeconds));
        requestFactory.setReadTimeout(Duration.ofSeconds(readTimeoutSeconds));
        RestClient restClient = RestClient.builder()
                .requestFactory(requestFactory)
                .build();
        return new DefaultTestingExecutor(restClient, new FlowUrlBuilder(environment),
                maxRequestBodyChars, maxResponseKb * 1024);
    }

    @Bean
    @ConditionalOnMissingBean
    public ApiTestingController apiTestingController(
            TestingExecutor testingExecutor, Environment environment) {
        // Defence-in-depth: execute stays protected (loopback / admin token /
        // login, or the allow-remote-access opt-out) even without the core
        // module's central protection interceptor.
        return new ApiTestingController(testingExecutor,
                MutatingAccessGuard.fromEnvironment(environment, "API testing"));
    }
}
