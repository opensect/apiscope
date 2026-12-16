package com.apiscope.flow.graph;

import com.apiscope.flow.autoconfigure.ApiTracingAutoConfiguration;
import com.apiscope.flow.tracing.TraceController;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The graph endpoints exist only when tracing is enabled (they aggregate
 * the span store) and disappear when the graph itself is switched off.
 */
class GraphTopologyRegistrationTest {

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    ApiTracingAutoConfiguration.class,
                    WebMvcAutoConfiguration.class,
                    DispatcherServletAutoConfiguration.class));

    @Test
    void graphEndpointsRegisteredWhenTracingEnabled() {
        runner.withPropertyValues("apiscope.tracing.enabled=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(GraphTopologyController.class);
                    RequestMappingHandlerMapping mapping =
                            context.getBean(RequestMappingHandlerMapping.class);
                    assertThat(mapping.getHandlerMethods().keySet())
                            .anySatisfy(info -> assertThat(info.getPatternValues())
                                    .contains("/apiscope/api/graph/topology"))
                            .anySatisfy(info -> assertThat(info.getPatternValues())
                                    .contains("/apiscope/api/graph/node"))
                            .anySatisfy(info -> assertThat(info.getPatternValues())
                                    .contains("/apiscope/api/graph/edge-traces"));
                });
    }

    @Test
    void graphControllerAbsentWhenGraphDisabled() {
        runner.withPropertyValues("apiscope.tracing.enabled=true",
                        "apiscope.graph.enabled=false")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(GraphTopologyController.class);
                    assertThat(context).hasSingleBean(TraceController.class);
                });
    }

    @Test
    void graphControllerAbsentWhenTracingDisabled() {
        runner.run(context ->
                assertThat(context).doesNotHaveBean(GraphTopologyController.class));
    }
}
