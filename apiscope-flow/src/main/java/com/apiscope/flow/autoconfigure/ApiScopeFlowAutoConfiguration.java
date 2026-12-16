package com.apiscope.flow.autoconfigure;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.apiscope.flow.sql.FlowStatementInspector;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;

@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(prefix = "apiscope.flow", name = "enabled", havingValue = "true", matchIfMissing = false)
@EnableAspectJAutoProxy
// Scan only the Flow Tracer's own packages. Scanning all of
// com.apiscope.flow would also pick up the API-testing and tracing
// controllers, which have their own auto-configurations that construct
// them with non-bean collaborators (e.g. LoopbackAccessGuard) — scanned
// copies are unwirable and duplicate the @Bean registrations.
@ComponentScan(basePackages = {
        "com.apiscope.flow.aspect",
        "com.apiscope.flow.controller",
        "com.apiscope.flow.executor",
        "com.apiscope.flow.registry",
        "com.apiscope.flow.serializer",
        "com.apiscope.flow.url"
})
public class ApiScopeFlowAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(ApiScopeFlowAutoConfiguration.class);

    /**
     * Connect timeout for traced calls. Together with the read timeout this
     * stays below the registry's 60 s SSE timeout, so a hung endpoint
     * produces a terminal error event instead of an SSE stream that silently
     * times out.
     */

    @Bean
    @ConditionalOnMissingBean
    public ObjectMapper flowObjectMapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        return mapper;
    }

    /**
     * RestClient for traced calls, with explicit connect/read timeouts.
     * {@code @ConditionalOnMissingBean} is retained: if the host application
     * defines its own {@link RestClient} bean it will be used instead, and
     * configuring timeouts on that client is then the host's responsibility.
     */
    @Bean
    @ConditionalOnMissingBean
    public RestClient flowRestClient(
            @org.springframework.beans.factory.annotation.Value(
                    "${apiscope.flow.connect-timeout-seconds:5}") long connectTimeoutSeconds,
            @org.springframework.beans.factory.annotation.Value(
                    "${apiscope.flow.read-timeout-seconds:45}") long readTimeoutSeconds) {
        // Redirects are not followed: a 3xx is the traced result, never
        // chased into another (possibly internal) address.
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
        requestFactory.setConnectTimeout(Duration.ofSeconds(connectTimeoutSeconds));
        requestFactory.setReadTimeout(Duration.ofSeconds(readTimeoutSeconds));
        return RestClient.builder()
                .requestFactory(requestFactory)
                .build();
    }

    @Configuration
    @ConditionalOnClass(name = "org.hibernate.resource.jdbc.spi.StatementInspector")
    static class HibernateConfig {

        private static final String STATEMENT_INSPECTOR_KEY =
                "hibernate.session_factory.statement_inspector";

        @Bean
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
         * <p>Note: an inspector registered programmatically through
         * Hibernate's {@code SessionFactoryBuilder} is not visible in these
         * properties and cannot be chained from here.
         */
        @Bean
        public HibernatePropertiesCustomizer flowHibernatePropertiesCustomizer(
                FlowStatementInspector inspector) {
            return props -> {
                Object existing = props.get(STATEMENT_INSPECTOR_KEY);
                if (existing == null || existing == inspector) {
                    props.put(STATEMENT_INSPECTOR_KEY, inspector);
                    return;
                }
                StatementInspector delegate = asStatementInspector(existing);
                if (delegate != null) {
                    props.put(STATEMENT_INSPECTOR_KEY, new FlowStatementInspector(delegate));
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
