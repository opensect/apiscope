package com.apiscope.flow.autoconfigure;

import com.apiscope.flow.guard.LoopbackAccessGuard;
import com.apiscope.flow.tracing.PeerCollector;
import com.apiscope.flow.tracing.SpanStore;
import com.apiscope.flow.tracing.TraceController;
import com.apiscope.flow.tracing.TracingFeignInterceptor;
import com.apiscope.flow.tracing.TracingFilter;
import com.apiscope.flow.tracing.TracingProperties;
import com.apiscope.flow.tracing.TracingRestTemplateInterceptor;
import com.apiscope.flow.tracing.TracingService;
import com.apiscope.flow.tracing.TracingWebClientFilter;
import feign.RequestInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.AllNestedConditions;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.client.RestTemplateCustomizer;
import org.springframework.boot.web.reactive.function.client.WebClientCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ConfigurationCondition.ConfigurationPhase;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * Distributed tracing: W3C trace-context propagation, server/client/db/
 * internal spans in a bounded in-memory store, and peer span collection.
 * Opt-in via {@code apiscope.tracing.enabled=true}; independent of the
 * Flow Tracer UI ({@code apiscope.flow.enabled}), though internal method
 * spans come from the flow aspect when that is enabled too.
 *
 * <p>Client propagation is registered per client type only when that
 * library is present ({@code @ConditionalOnClass}, optional dependencies)
 * — RestTemplate/WebClient via Boot customizers, Feign via a
 * {@link RequestInterceptor} bean OpenFeign picks up automatically.</p>
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Conditional(ApiTracingAutoConfiguration.TracingEnabledCondition.class)
@EnableConfigurationProperties(TracingProperties.class)
public class ApiTracingAutoConfiguration {

    /**
     * Both gates must pass: APIScope itself enabled (default) and tracing
     * explicitly opted in. {@code @ConditionalOnProperty} is not repeatable,
     * so the pair is expressed as nested conditions.
     */
    static class TracingEnabledCondition extends AllNestedConditions {

        TracingEnabledCondition() {
            super(ConfigurationPhase.PARSE_CONFIGURATION);
        }

        @ConditionalOnProperty(prefix = "apiscope", name = "enabled",
                havingValue = "true", matchIfMissing = true)
        static class ApiScopeEnabled {}

        @ConditionalOnProperty(prefix = "apiscope.tracing", name = "enabled",
                havingValue = "true", matchIfMissing = false)
        static class TracingEnabled {}
    }

    @Bean
    @ConditionalOnMissingBean
    public SpanStore spanStore(TracingProperties properties) {
        return new SpanStore(properties.maxSpans());
    }

    @Bean
    @ConditionalOnMissingBean
    public TracingService tracingService(TracingProperties properties, SpanStore spanStore,
                                         Environment environment) {
        return new TracingService(properties, spanStore, environment);
    }

    @Bean
    @ConditionalOnMissingBean
    public PeerCollector peerCollector(TracingProperties properties) {
        return new PeerCollector(properties);
    }

    @Bean
    @ConditionalOnMissingBean
    public TraceController traceController(
            TracingService tracingService, PeerCollector peerCollector,
            TracingProperties properties,
            @Value("${apiscope.flow.allow-remote-access:false}") boolean allowRemoteAccess) {
        return new TraceController(tracingService, peerCollector, properties,
                new LoopbackAccessGuard(allowRemoteAccess, "Flow tracer"));
    }

    @Bean
    public FilterRegistrationBean<TracingFilter> tracingFilter(TracingService tracingService) {
        FilterRegistrationBean<TracingFilter> registration =
                new FilterRegistrationBean<>(new TracingFilter(tracingService));
        registration.addUrlPatterns("/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return registration;
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(RestTemplate.class)
    static class RestTemplateTracingConfig {
        @Bean
        RestTemplateCustomizer tracingRestTemplateCustomizer(TracingService tracingService) {
            TracingRestTemplateInterceptor interceptor =
                    new TracingRestTemplateInterceptor(tracingService);
            return restTemplate -> restTemplate.getInterceptors().add(interceptor);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.web.reactive.function.client.WebClient")
    static class WebClientTracingConfig {
        @Bean
        WebClientCustomizer tracingWebClientCustomizer(TracingService tracingService) {
            TracingWebClientFilter filter = new TracingWebClientFilter(tracingService);
            return builder -> builder.filter(filter);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "feign.RequestInterceptor")
    static class FeignTracingConfig {
        @Bean
        RequestInterceptor tracingFeignInterceptor() {
            return new TracingFeignInterceptor();
        }
    }
}
