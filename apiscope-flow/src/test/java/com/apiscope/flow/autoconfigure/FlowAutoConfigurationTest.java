package com.apiscope.flow.autoconfigure;

import com.apiscope.flow.aspect.FlowAspect;
import com.apiscope.flow.controller.FlowController;
import com.apiscope.flow.testing.ApiTestingController;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Flow auto-configuration must not hijack host beans and must honour
 * the apiscope.enabled master switch even under host component scans.
 */
class FlowAutoConfigurationTest {

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    ApiScopeFlowAutoConfiguration.class,
                    ApiTestingAutoConfiguration.class,
                    ApiTracingAutoConfiguration.class,
                    WebMvcAutoConfiguration.class,
                    DispatcherServletAutoConfiguration.class));

    @Test
    void flowEnabled_contributesNoObjectMapperOrRestClientBean() {
        ObjectMapper hostMapper = new ObjectMapper();
        runner.withPropertyValues("apiscope.flow.enabled=true")
                .withBean(ObjectMapper.class, () -> hostMapper)
                .run(context -> {
                    assertThat(context).hasSingleBean(FlowController.class);
                    assertThat(context).hasSingleBean(FlowAspect.class);
                    // Host mapper untouched and still the only one.
                    assertThat(context.getBean(ObjectMapper.class))
                            .isSameAs(hostMapper);
                    assertThat(context).doesNotHaveBean("flowObjectMapper");
                    assertThat(context).doesNotHaveBean("flowRestClient");
                    assertThat(context.getBeansOfType(RestClient.class))
                            .isEmpty();
                });
    }

    @Test
    void masterSwitchOff_disablesFlowTestingAndTracing() {
        runner.withPropertyValues(
                        "apiscope.enabled=false",
                        "apiscope.flow.enabled=true",
                        "apiscope.tracing.enabled=true")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(FlowController.class);
                    assertThat(context).doesNotHaveBean(FlowAspect.class);
                    assertThat(context).doesNotHaveBean(ApiTestingController.class);
                    assertThat(context).doesNotHaveBean(
                            com.apiscope.flow.tracing.TraceController.class);
                    assertThat(context).doesNotHaveBean(
                            com.apiscope.flow.graph.GraphTopologyController.class);
                });
    }

    @Configuration
    @ComponentScan("com.apiscope.flow")
    static class HostScanConfig {
    }

    @Test
    void masterSwitchOff_hostComponentScanRegistersNothing() {
        new WebApplicationContextRunner()
                .withUserConfiguration(HostScanConfig.class)
                .withConfiguration(AutoConfigurations.of(
                        WebMvcAutoConfiguration.class,
                        DispatcherServletAutoConfiguration.class))
                .withPropertyValues(
                        "apiscope.enabled=false",
                        "apiscope.flow.enabled=true",
                        "apiscope.tracing.enabled=true")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(FlowController.class);
                    assertThat(context).doesNotHaveBean(ApiTestingController.class);
                    assertThat(context).doesNotHaveBean(
                            com.apiscope.flow.tracing.TraceController.class);
                    assertThat(context).doesNotHaveBean(
                            com.apiscope.flow.graph.GraphTopologyController.class);
                });
    }
}
