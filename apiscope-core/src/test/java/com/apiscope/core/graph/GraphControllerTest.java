package com.apiscope.core.graph;

import com.apiscope.core.config.ApiScopeProperties;
import com.example.shop.ShopFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GraphControllerTest {

    private GraphController controller(AnnotationConfigApplicationContext context,
                                       TrafficRecorder recorder,
                                       ApiScopeProperties props) {
        var endpoints = List.of(GraphTestSupport.endpoint(
                "shop", "GET", "/api/orders", "OrderController", "com.example.shop"));
        MockEnvironment environment = new MockEnvironment()
                .withProperty("spring.application.name", "shop");
        BeanGraphService beanGraph =
                new BeanGraphService(context, () -> endpoints, environment, props);
        DatabaseSchemaService database =
                new DatabaseSchemaService(() -> null, beanGraph, props);
        return new GraphController(beanGraph, database, recorder, props);
    }

    private AnnotationConfigApplicationContext shopContext() {
        AnnotationConfigApplicationContext context =
                new AnnotationConfigApplicationContext();
        context.register(ShopFixtures.ShopConfig.class,
                ShopFixtures.OrderController.class,
                ShopFixtures.OrderService.class);
        context.refresh();
        return context;
    }

    @Test
    void beansAndDatabaseShapes() {
        try (var context = shopContext()) {
            GraphController controller = controller(context,
                    new TrafficRecorder(10, 180, 500), GraphTestSupport.props());

            BeanGraphResponse beans = controller.beans().getBody();
            assertThat(beans).isNotNull();
            assertThat(beans.nodes()).isNotEmpty();
            assertThat(beans.generatedAtEpochMs()).isPositive();

            DatabaseSchemaResponse database = controller.database().getBody();
            assertThat(database).isNotNull();
            assertThat(database.available()).isFalse();
            assertThat(database.reason()).contains("EntityManagerFactory");
            assertThat(database.tables()).isEmpty();
        }
    }

    @Test
    void trafficDefaultsClampsAndReportsSettings() {
        try (var context = shopContext()) {
            TrafficRecorder recorder = new TrafficRecorder(10, 180, 500);
            recorder.record("GET", "/api/orders", 200, 42,
                    System.currentTimeMillis());
            GraphController controller =
                    controller(context, recorder, GraphTestSupport.props());

            TrafficResponse defaults = controller.traffic(null).getBody();
            assertThat(defaults).isNotNull();
            assertThat(defaults.windowMinutes()).isEqualTo(60);
            assertThat(defaults.windowOptionsMinutes())
                    .containsExactly(5, 15, 60, 360);
            assertThat(defaults.bucketSeconds()).isEqualTo(10);
            assertThat(defaults.retentionBuckets()).isEqualTo(180);
            assertThat(defaults.refreshSeconds()).isEqualTo(5);
            assertThat(defaults.truncated()).isFalse();
            assertThat(defaults.endpoints()).hasSize(1);
            assertThat(defaults.endpoints().get(0).totalRequests()).isEqualTo(1);

            assertThat(controller.traffic(0).getBody().windowMinutes()).isEqualTo(1);
            assertThat(controller.traffic(999_999).getBody().windowMinutes())
                    .isEqualTo(10_080);
            assertThat(controller.traffic(15).getBody().windowMinutes()).isEqualTo(15);
        }
    }

    @Test
    void trafficConfigurationBuildsRecorderFromPropertiesAndRegistersFilter() {
        GraphTrafficConfiguration configuration = new GraphTrafficConfiguration();
        ApiScopeProperties props = GraphTestSupport.props(
                new ApiScopeProperties.Graph(true, 60, List.of(60), 5, 200,
                        30, 90, 123, 300, 20));

        TrafficRecorder recorder = configuration.apiscopeTrafficRecorder(props);
        assertThat(recorder.bucketSeconds()).isEqualTo(30);
        assertThat(recorder.retentionBuckets()).isEqualTo(90);
        assertThat(recorder.maxEndpoints()).isEqualTo(123);

        var registration = configuration.apiscopeTrafficRecordingFilter(recorder);
        assertThat(registration.getUrlPatterns()).containsExactly("/*");
        assertThat(registration.getOrder())
                .isEqualTo(org.springframework.core.Ordered.LOWEST_PRECEDENCE);
    }
}
