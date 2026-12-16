package com.apiscope.core.graph;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class BeanTypesTest {

    @Test
    void apiScopeLibraryPackagesAreFramework() {
        assertThat(BeanTypes.isFrameworkName(
                "com.apiscope.core.graph.GraphController")).isTrue();
        assertThat(BeanTypes.isFrameworkName(
                "com.apiscope.flow.tracing.TracingService")).isTrue();
        assertThat(BeanTypes.isFrameworkName(
                "com.apiscope.autoconfigure.ApiScopeAutoConfiguration")).isTrue();
    }

    @Test
    void hostAppsUnderComApiScopeStillAppear() {
        // The sample app lives in com.apiscope.sample — filtering the whole
        // com.apiscope tree would hide every one of its beans.
        assertThat(BeanTypes.isFrameworkName(
                "com.apiscope.sample.billing.InvoiceController")).isFalse();
        assertThat(BeanTypes.isFrameworkName(
                "com.example.shop.OrderService")).isFalse();
    }

    @Test
    void infrastructureLibrariesAreFramework() {
        assertThat(BeanTypes.isFrameworkName(
                "com.zaxxer.hikari.HikariDataSource")).isTrue();
        assertThat(BeanTypes.isFrameworkName("feign.Request$Options")).isTrue();
        assertThat(BeanTypes.isFrameworkName(
                "org.springframework.web.servlet.DispatcherServlet")).isTrue();
    }
}
