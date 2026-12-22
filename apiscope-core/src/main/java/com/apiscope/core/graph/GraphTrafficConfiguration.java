package com.apiscope.core.graph;

import com.apiscope.core.config.ApiScopeProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * Wires traffic recording for the graph view: a bounded
 * {@link TrafficRecorder} built from {@code apiscope.graph.*} and the
 * recording filter at low precedence (it only observes; it must not
 * interfere with security or other host filters).
 *
 * <p>With {@code apiscope.graph.enabled=false} neither bean exists, so
 * nothing is recorded and the graph endpoints are not registered.</p>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "apiscope.graph.enabled",
        havingValue = "true", matchIfMissing = true)
public class GraphTrafficConfiguration {

    @Bean("apiscopeTrafficRecorder")
    public TrafficRecorder apiscopeTrafficRecorder(ApiScopeProperties properties) {
        ApiScopeProperties.Graph graph = properties.graph();
        return new TrafficRecorder(graph.trafficBucketSeconds(),
                graph.trafficRetentionBuckets(), graph.trafficMaxEndpoints(),
                graph.trafficMaxSamplesPerBucket(),
                graph.trafficMaxTotalBuckets(),
                graph.trafficMaxTotalSamples());
    }

    @Bean("apiscopeTrafficRecordingFilter")
    public FilterRegistrationBean<TrafficRecordingFilter>
            apiscopeTrafficRecordingFilter(TrafficRecorder recorder) {
        FilterRegistrationBean<TrafficRecordingFilter> registration =
                new FilterRegistrationBean<>(new TrafficRecordingFilter(recorder));
        registration.addUrlPatterns("/*");
        registration.setOrder(Ordered.LOWEST_PRECEDENCE);
        return registration;
    }
}
