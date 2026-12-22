package com.apiscope.flow.autoconfigure;

import com.apiscope.flow.graph.GraphSettings;
import com.apiscope.flow.graph.GraphTopologyController;
import com.apiscope.flow.guard.EnabledConditions;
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
import org.springframework.context.annotation.Import;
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
@Conditional(EnabledConditions.TracingEnabled.class)
@EnableConfigurationProperties(TracingProperties.class)
@Import(HibernateStatementInspectorConfiguration.class)
public class ApiTracingAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(value = SpanStore.class, name = "spanStore")
    public SpanStore spanStore(TracingProperties properties) {
        return new SpanStore(properties.maxSpans());
    }

    @Bean
    @ConditionalOnMissingBean(value = TracingService.class, name = "tracingService")
    public TracingService tracingService(TracingProperties properties, SpanStore spanStore,
                                         Environment environment) {
        return new TracingService(
                resolveEffectivePeers(properties, environment), spanStore, environment);
    }

    @Bean
    @ConditionalOnMissingBean(value = PeerCollector.class, name = "peerCollector")
    public PeerCollector peerCollector(TracingProperties properties,
                                       Environment environment) {
        return new PeerCollector(resolveEffectivePeers(properties, environment));
    }

    @Bean
    @ConditionalOnMissingBean(value = TraceController.class, name = "traceController")
    public TraceController traceController(
            TracingService tracingService, PeerCollector peerCollector,
            TracingProperties properties, Environment environment) {
        // Trace/span reads keep the loopback-only guard: neither the
        // admin token/login accepted by execute nor the execute-only
        // allow-remote-access opt-out broadens trace-read access. The
        // trusted-proxy list is shared so a same-host proxy cannot make
        // remote callers look like loopback.
        return new TraceController(tracingService, peerCollector,
                resolveEffectivePeers(properties, environment),
                new LoopbackAccessGuard("Flow tracer",
                        FlowGuardSettings.fromEnvironment(environment)
                                .trustedProxies()));
    }

    /**
     * Topology graph over the span store. Registered here so it exists
     * only when tracing is enabled (the UI explains the 404 otherwise),
     * and removed entirely by {@code apiscope.graph.enabled=false}. The
     * data is trace-derived, so it keeps the loopback-only guard.
     */
    @Bean
    @ConditionalOnMissingBean(value = GraphTopologyController.class,
            name = "graphTopologyController")
    @ConditionalOnProperty(prefix = "apiscope.graph", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public GraphTopologyController graphTopologyController(
            TracingService tracingService, PeerCollector peerCollector,
            Environment environment) {
        return new GraphTopologyController(tracingService, peerCollector,
                GraphSettings.fromEnvironment(environment),
                new LoopbackAccessGuard("APIScope graph",
                        FlowGuardSettings.fromEnvironment(environment)
                                .trustedProxies()));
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
                ? (properties.peerToken() == null
                        ? null : properties.peerToken().trim())
                : sharedToken.trim();
        String sharedProxy = binder
                .bind("apiscope.peer-proxy", Bindable.of(String.class))
                .orElse(null);
        List<String> sharedNoProxy = binder
                .bind("apiscope.peer-no-proxy",
                        Bindable.listOf(String.class))
                .orElse(List.of());
        return properties.withPeersAndToken(peers, token)
                .withPeerProxy(sharedProxy, sharedNoProxy);
    }

    @Bean
    @ConditionalOnMissingBean(name = "tracingFilter")
    public FilterRegistrationBean<TracingFilter> tracingFilter(
            TracingService tracingService, Environment environment,
            org.springframework.beans.factory.ObjectProvider<
                    com.apiscope.flow.spi.TraceEventSink> traceEventSink) {
        GraphSettings graph = GraphSettings.fromEnvironment(environment);
        boolean recordAll = graph.enabled() && graph.recordAllRequests();
        // A flow trace id is honoured only while that trace is actually
        // registered/active in the SSE registry; without the flow tracer
        // there is no registry, so the header is ignored entirely.
        FilterRegistrationBean<TracingFilter> registration =
                new FilterRegistrationBean<>(new TracingFilter(tracingService,
                        recordAll,
                        traceId -> {
                            com.apiscope.flow.spi.TraceEventSink sink =
                                    traceEventSink.getIfAvailable();
                            return sink != null && sink.isTraceActive(traceId);
                        }));
        registration.addUrlPatterns("/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return registration;
    }

    @Configuration(proxyBeanMethods = false)
    @Conditional(EnabledConditions.TracingEnabled.class)
    @ConditionalOnClass(RestTemplate.class)
    static class RestTemplateTracingConfig {
        @Bean
        @ConditionalOnMissingBean(name = "tracingRestTemplateCustomizer")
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
    @Conditional(EnabledConditions.TracingEnabled.class)
    @ConditionalOnClass(RestClient.class)
    static class RestClientTracingConfig {
        @Bean
        @ConditionalOnMissingBean(name = "tracingRestClientCustomizer")
        RestClientCustomizer tracingRestClientCustomizer(TracingService tracingService) {
            TracingRestTemplateInterceptor interceptor =
                    new TracingRestTemplateInterceptor(tracingService);
            return builder -> builder.requestInterceptor(interceptor);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Conditional(EnabledConditions.TracingEnabled.class)
    @ConditionalOnClass(name = "org.springframework.web.reactive.function.client.WebClient")
    static class WebClientTracingConfig {
        @Bean
        @ConditionalOnMissingBean(name = "tracingWebClientCustomizer")
        WebClientCustomizer tracingWebClientCustomizer(TracingService tracingService) {
            TracingWebClientFilter filter = new TracingWebClientFilter(tracingService);
            return builder -> builder.filter(filter);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Conditional(EnabledConditions.TracingEnabled.class)
    @ConditionalOnClass(name = "feign.RequestInterceptor")
    static class FeignTracingConfig {
        @Bean
        @ConditionalOnMissingBean(name = "tracingFeignInterceptor")
        RequestInterceptor tracingFeignInterceptor() {
            return new TracingFeignInterceptor();
        }
    }
}
