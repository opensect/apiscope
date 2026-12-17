package com.apiscope.flow.autoconfigure;

import com.apiscope.flow.aspect.FlowAspect;
import com.apiscope.flow.controller.FlowController;
import com.apiscope.flow.executor.FlowExecutorService;
import com.apiscope.flow.guard.EnabledConditions;
import com.apiscope.flow.registry.FlowSseRegistry;
import com.apiscope.flow.serializer.TraceSerializer;
import com.apiscope.flow.sql.FlowStatementInspector;
import com.apiscope.flow.tracing.TracingService;
import com.apiscope.flow.url.FlowUrlBuilder;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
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
public class ApiScopeFlowAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(ApiScopeFlowAutoConfiguration.class);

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
            @Value("${apiscope.flow.read-timeout-seconds:45}") long readTimeoutSeconds) {
        return new FlowExecutorService(registry, urlBuilder,
                flowRestClient(connectTimeoutSeconds, readTimeoutSeconds),
                flowAspect, tracingServiceProvider);
    }

    @Bean
    @ConditionalOnMissingBean(value = FlowController.class, name = "flowController")
    public FlowController flowController(FlowSseRegistry registry,
                                         FlowExecutorService executor,
                                         FlowUrlBuilder urlBuilder,
                                         Environment environment) {
        return new FlowController(registry, executor, urlBuilder, environment);
    }

    @Configuration(proxyBeanMethods = false)
    @Conditional(EnabledConditions.FlowEnabled.class)
    @ConditionalOnClass(name = "org.hibernate.resource.jdbc.spi.StatementInspector")
    static class HibernateConfig {

        private static final String STATEMENT_INSPECTOR_KEY =
                "hibernate.session_factory.statement_inspector";

        @Bean
        @ConditionalOnMissingBean(value = FlowStatementInspector.class,
                name = "flowStatementInspector")
        public FlowStatementInspector flowStatementInspector() {
            return new FlowStatementInspector();
        }

        /**
         * Register Flow's inspector without silently discarding a host
         * inspector: if one is already configured (instance, class or class
         * name — all forms Hibernate accepts), Flow's inspector chains to it
         * and returns its result. If an existing inspector cannot be
         * instantiated for chaining, it is left untouched (host SQL rewriting
         * keeps working; Flow SQL capture is disabled) rather than replaced.
         *
         * <p>Ordered last so host customizers run first and whatever they
         * configured is what gets chained — a host customizer can no longer
         * silently replace Flow's inspector by running after it. If a
         * same-order host customizer still wins, the warning below is the
         * detectable signal when chaining is impossible.</p>
         *
         * <p>Note: an inspector registered programmatically through
         * Hibernate's {@code SessionFactoryBuilder} is not visible in these
         * properties and cannot be chained from here.</p>
         */
        @Bean
        @Order(Ordered.LOWEST_PRECEDENCE)
        @ConditionalOnMissingBean(name = "flowHibernatePropertiesCustomizer")
        public HibernatePropertiesCustomizer flowHibernatePropertiesCustomizer(
                FlowStatementInspector inspector) {
            return props -> {
                Object existing = props.get(STATEMENT_INSPECTOR_KEY);
                if (existing == null || existing == inspector
                        || existing instanceof FlowStatementInspector) {
                    if (existing == null) {
                        props.put(STATEMENT_INSPECTOR_KEY, inspector);
                    }
                    return;
                }
                StatementInspector delegate = asStatementInspector(existing);
                if (delegate != null) {
                    props.put(STATEMENT_INSPECTOR_KEY, new FlowStatementInspector(delegate));
                    log.info("Flow: chaining Hibernate statement inspector {} "
                            + "so host SQL handling and Flow capture both run",
                            existing.getClass().getName());
                } else {
                    log.warn("Flow: existing Hibernate statement inspector ({}) could not be "
                            + "chained; leaving it in place and disabling Flow SQL capture",
                            existing);
                }
            };
        }

        /** Resolve an existing inspector configured as instance, Class or class name. */
        private StatementInspector asStatementInspector(Object existing) {
            if (existing instanceof StatementInspector statementInspector) {
                return statementInspector;
            }
            try {
                Class<?> type;
                if (existing instanceof Class<?> clazz) {
                    type = clazz;
                } else if (existing instanceof String className) {
                    type = Class.forName(className);
                } else {
                    return null;
                }
                if (!StatementInspector.class.isAssignableFrom(type)) {
                    return null;
                }
                return (StatementInspector) type.getDeclaredConstructor().newInstance();
            } catch (Throwable t) {
                log.warn("Flow: could not instantiate existing Hibernate statement inspector {}: {}",
                        existing, t.toString());
                return null;
            }
        }
    }
}
