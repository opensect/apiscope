package com.apiscope.flow.autoconfigure;

import com.apiscope.flow.aspect.FlowAspect;
import com.apiscope.flow.controller.FlowController;
import com.apiscope.flow.executor.FlowExecutorService;
import com.apiscope.flow.guard.EnabledConditions;
import com.apiscope.flow.registry.FlowSseRegistry;
import com.apiscope.flow.serializer.TraceSerializer;
import com.apiscope.flow.tracing.TracingService;
import com.apiscope.flow.url.FlowUrlBuilder;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;

/**
 * Flow Tracer wiring. Opt-in via {@code apiscope.flow.enabled=true} and
 * always subordinate to the {@code apiscope.enabled} master switch.
 *
 * <p>Every collaborator is constructed here and the tracer's
 * {@link ObjectMapper} / {@link RestClient} are deliberately
 * <em>not</em> exposed as beans: a {@code @ConditionalOnMissingBean}
 * mapper/client from an auto-configuration that sorts before Jackson /
 * the host's own configuration would hijack the host's
 * {@code ObjectMapper} and {@code RestClient} injection points, and
 * reusing a host {@code RestClient} would leak its default headers,
 * interceptors and redirect behaviour into traced execution. This
 * mirrors {@link ApiTestingAutoConfiguration}'s internal construction.</p>
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Conditional(EnabledConditions.FlowEnabled.class)
@EnableAspectJAutoProxy
@Import(HibernateStatementInspectorConfiguration.class)
public class ApiScopeFlowAutoConfiguration {

    /** The tracer's own mapper; never a bean (see class Javadoc). */
    static ObjectMapper flowObjectMapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        return mapper;
    }

    /**
     * The tracer's own client; never a bean. Redirects are not followed:
     * a 3xx is the traced result, never chased into another (possibly
     * internal) address. Timeouts are clamped so a hung endpoint still
     * produces a terminal SSE event inside the registry's 60 s stream
     * timeout, whatever the configured values say.
     */
    static RestClient flowRestClient(long connectTimeoutSeconds, long readTimeoutSeconds) {
        SimpleClientHttpRequestFactory requestFactory =
                new SimpleClientHttpRequestFactory() {
                    @Override
                    protected void prepareConnection(java.net.HttpURLConnection connection,
                                                     String httpMethod)
                            throws java.io.IOException {
                        super.prepareConnection(connection, httpMethod);
                        connection.setInstanceFollowRedirects(false);
                    }
                };
        requestFactory.setConnectTimeout(
                Duration.ofSeconds(clamp(connectTimeoutSeconds, 1, 30)));
        requestFactory.setReadTimeout(
                Duration.ofSeconds(clamp(readTimeoutSeconds, 1, 55)));
        return RestClient.builder()
                .requestFactory(requestFactory)
                .build();
    }

    static long clamp(long value, long min, long max) {
        return Math.max(min, Math.min(max, value));
    }

    @Bean
    @ConditionalOnMissingBean(value = FlowSseRegistry.class, name = "flowSseRegistry")
    public FlowSseRegistry flowSseRegistry() {
        return new FlowSseRegistry(flowObjectMapper());
    }

    @Bean
    @ConditionalOnMissingBean(value = TraceSerializer.class, name = "traceSerializer")
    public TraceSerializer traceSerializer() {
        return new TraceSerializer(flowObjectMapper());
    }

    @Bean
    @ConditionalOnMissingBean(value = FlowUrlBuilder.class, name = "flowUrlBuilder")
    public FlowUrlBuilder flowUrlBuilder(Environment environment) {
        return new FlowUrlBuilder(environment);
    }

    @Bean
    @ConditionalOnMissingBean(value = FlowAspect.class, name = "flowAspect")
    public FlowAspect flowAspect(FlowSseRegistry registry, TraceSerializer serializer,
                                 ObjectProvider<TracingService> tracingServiceProvider) {
        return new FlowAspect(registry, serializer, tracingServiceProvider);
    }

    @Bean
    @ConditionalOnMissingBean(value = FlowExecutorService.class, name = "flowExecutorService")
    public FlowExecutorService flowExecutorService(
            FlowSseRegistry registry, FlowUrlBuilder urlBuilder, FlowAspect flowAspect,
            ObjectProvider<TracingService> tracingServiceProvider,
            @Value("${apiscope.flow.connect-timeout-seconds:5}") long connectTimeoutSeconds,
            @Value("${apiscope.flow.read-timeout-seconds:45}") long readTimeoutSeconds,
            @Value("${apiscope.flow.execution-timeout-seconds:50}") long executionTimeoutSeconds) {
        return new FlowExecutorService(registry, urlBuilder,
                flowRestClient(connectTimeoutSeconds, readTimeoutSeconds),
                flowAspect, tracingServiceProvider,
                clamp(executionTimeoutSeconds, 1, 55) * 1000L);
    }

    @Bean
    @ConditionalOnMissingBean(value = FlowController.class, name = "flowController")
    public FlowController flowController(FlowSseRegistry registry,
                                         FlowExecutorService executor,
                                         FlowUrlBuilder urlBuilder,
                                         Environment environment) {
        return new FlowController(registry, executor, urlBuilder, environment);
    }

}
