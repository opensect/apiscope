package com.apiscope.flow.autoconfigure;

import com.apiscope.flow.graph.GraphSettings;
import com.apiscope.flow.graph.GraphTopologyController;
import com.apiscope.flow.guard.FlowGuardSettings;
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
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.AllNestedConditions;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.web.client.RestClientCustomizer;
import org.springframework.boot.web.client.RestTemplateCustomizer;
import org.springframework.boot.web.reactive.function.client.WebClientCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ConfigurationCondition.ConfigurationPhase;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.List;

/**
 * Distributed tracing: W3C trace-context propagation, server/client/db/
 * internal spans in a bounded in-memory store, and peer span collection.
 * Opt-in via {@code apiscope.tracing.enabled=true}; independent of the
 * Flow Tracer UI ({@code apiscope.flow.enabled}), though internal method
 * spans come from the flow aspect when that is enabled too.
 *
 * <p>Peer configuration is shared with endpoint aggregation: non-empty
 * {@code apiscope.peers} wins over {@code apiscope.tracing.peers}, and
 * {@code apiscope.peer-token} wins over
 * {@code apiscope.tracing.peer-token}. Flow has no core dependency, so
 * the shared values are resolved from the {@link Environment} with the
 * Boot {@link Binder} and folded into a resolved
 * {@link TracingProperties} copy used by the collector and controller
 * (so incoming peer span requests accept the shared token too).
 * Aggregation itself works whether or not tracing is enabled.</p>
 *
 * <p>Client propagation is registered per client type only when that
 * library is present ({@code @ConditionalOnClass}, optional dependencies)
 * — RestTemplate/RestClient/WebClient via Boot customizers, Feign via a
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
        return new TracingService(
                resolveEffectivePeers(properties, environment), spanStore, environment);
    }

    @Bean
    @ConditionalOnMissingBean
    public PeerCollector peerCollector(TracingProperties properties,
                                       Environment environment) {
        return new PeerCollector(resolveEffectivePeers(properties, environment));
    }

    @Bean
    @ConditionalOnMissingBean
    public TraceController traceController(
            TracingService tracingService, PeerCollector peerCollector,
            TracingProperties properties, Environment environment) {
        // Trace/span reads keep the loopback-only guard: the admin token and
        // login accepted by execute must not broaden trace-read access.
        boolean allowRemoteAccess =
                FlowGuardSettings.fromEnvironment(environment).allowRemoteAccess();
        return new TraceController(tracingService, peerCollector,
                resolveEffectivePeers(properties, environment),
                new LoopbackAccessGuard(allowRemoteAccess, "Flow tracer"));
    }

    /**
     * Topology graph over the span store. Registered here so it exists
     * only when tracing is enabled (the UI explains the 404 otherwise),
     * and removed entirely by {@code apiscope.graph.enabled=false}. The
     * data is trace-derived, so it keeps the loopback-only guard.
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "apiscope.graph", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public GraphTopologyController graphTopologyController(
            TracingService tracingService, PeerCollector peerCollector,
            Environment environment) {
        boolean allowRemoteAccess =
                FlowGuardSettings.fromEnvironment(environment).allowRemoteAccess();
        return new GraphTopologyController(tracingService, peerCollector,
                GraphSettings.fromEnvironment(environment),
                new LoopbackAccessGuard(allowRemoteAccess, "APIScope graph"));
    }

    /**
     * Effective peer configuration: shared {@code apiscope.peers} /
     * {@code apiscope.peer-token} win when set, otherwise the
     * tracing-specific values apply. Never logs peer URLs or the token.
     */
    static TracingProperties resolveEffectivePeers(TracingProperties properties,
                                                   Environment environment) {
        Binder binder = Binder.get(environment);
        List<String> sharedPeers = binder
                .bind("apiscope.peers", Bindable.listOf(String.class))
                .orElse(List.of());
        String sharedToken = binder
                .bind("apiscope.peer-token", Bindable.of(String.class))
                .orElse(null);
        List<String> peers = sharedPeers == null || sharedPeers.isEmpty()
                ? properties.peers() : sharedPeers;
        String token = sharedToken == null || sharedToken.isBlank()
                ? properties.peerToken() : sharedToken.trim();
        return properties.withPeersAndToken(peers, token);
    }

    @Bean
    public FilterRegistrationBean<TracingFilter> tracingFilter(
            TracingService tracingService, Environment environment) {
        GraphSettings graph = GraphSettings.fromEnvironment(environment);
        boolean recordAll = graph.enabled() && graph.recordAllRequests();
        FilterRegistrationBean<TracingFilter> registration =
                new FilterRegistrationBean<>(new TracingFilter(tracingService, recordAll));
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

    /**
     * RestClient shares the {@code ClientHttpRequestInterceptor} API with
     * RestTemplate, so the same interceptor propagates traceparent and
     * records the client span for both. Registered through Boot's
     * {@link RestClientCustomizer}, which the auto-configured
     * {@code RestClient.Builder} applies — clients built from that builder
     * are traced with no code change.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(RestClient.class)
    static class RestClientTracingConfig {
        @Bean
        RestClientCustomizer tracingRestClientCustomizer(TracingService tracingService) {
            TracingRestTemplateInterceptor interceptor =
                    new TracingRestTemplateInterceptor(tracingService);
            return builder -> builder.requestInterceptor(interceptor);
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
