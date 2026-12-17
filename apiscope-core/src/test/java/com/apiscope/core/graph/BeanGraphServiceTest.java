package com.apiscope.core.graph;

import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.example.shop.ShopFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class BeanGraphServiceTest {

    private AnnotationConfigApplicationContext shopContext() {
        AnnotationConfigApplicationContext context =
                new AnnotationConfigApplicationContext();
        context.register(ShopFixtures.ShopConfig.class,
                ShopFixtures.OrderController.class,
                ShopFixtures.OrderService.class,
                ShopFixtures.AuditComponent.class);
        context.registerBeanDefinition("legacyComponent",
                BeanDefinitionBuilder
                        .genericBeanDefinition(ShopFixtures.LegacyComponent.class)
                        .addConstructorArgReference("orderService")
                        .getBeanDefinition());
        context.refresh();
        return context;
    }

    private BeanGraphService service(AnnotationConfigApplicationContext context,
                                     List<ApiEndpointMetadata> endpoints,
                                     com.apiscope.core.config.ApiScopeProperties props) {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("spring.application.name", "shop");
        return new BeanGraphService(context, () -> endpoints, environment, props);
    }

    private List<ApiEndpointMetadata> endpoints() {
        return List.of(
                GraphTestSupport.endpoint("shop", "GET", "/api/orders",
                        "OrderController", "com.example.shop"),
                GraphTestSupport.endpoint("shop", "POST", "/api/orders",
                        "OrderController", "com.example.shop"),
                // Aggregated peer endpoint: same controller name, other
                // service — must not attach to the local bean.
                GraphTestSupport.endpoint("billing", "GET", "/api/peer-orders",
                        "OrderController", "com.example.shop"));
    }

    @Test
    void buildsLayeredGraphWithEdgesAndLocalEndpointsOnly() {
        try (var context = shopContext()) {
            BeanGraphResponse graph = service(context, endpoints(),
                    GraphTestSupport.props()).graph();

            assertThat(graph.truncated()).isFalse();
            var nodesById = new java.util.HashMap<String, BeanGraphResponse.Node>();
            graph.nodes().forEach(node -> nodesById.put(node.id(), node));

            assertThat(nodesById).containsKeys("orderController", "orderService",
                    "orderRepository", "auditComponent", "greetingService",
                    "legacyComponent");
            // Framework and JDK beans are filtered out.
            assertThat(nodesById).doesNotContainKeys(
                    "frameworkEnvironment", "applicationLabel");
            assertThat(graph.nodes()).allSatisfy(node ->
                    assertThat(node.className())
                            .doesNotStartWith("org.springframework.")
                            .doesNotStartWith("java.")
                            .doesNotStartWith("com.apiscope."));

            assertThat(nodesById.get("orderController").layer()).isEqualTo("controller");
            assertThat(nodesById.get("orderService").layer()).isEqualTo("service");
            assertThat(nodesById.get("orderRepository").layer()).isEqualTo("repository");
            assertThat(nodesById.get("auditComponent").layer()).isEqualTo("component");
            assertThat(nodesById.get("legacyComponent").layer()).isEqualTo("other");
            // JDK proxy unwrapped to its application interface.
            assertThat(nodesById.get("greetingService").label())
                    .isEqualTo("GreetingService");
            assertThat(nodesById.get("greetingService").layer()).isEqualTo("service");

            // Local endpoints only; the peer endpoint is not attached.
            assertThat(nodesById.get("orderController").endpoints())
                    .containsExactly(
                            new BeanGraphResponse.EndpointRef("GET", "/api/orders"),
                            new BeanGraphResponse.EndpointRef("POST", "/api/orders"));
            assertThat(nodesById.get("orderService").endpoints()).isEmpty();

            assertThat(graph.edges()).contains(
                    // Constructor injection, inferred from types.
                    new BeanGraphResponse.Edge("orderController", "orderService",
                            "type-match"),
                    new BeanGraphResponse.Edge("orderService", "orderRepository",
                            "type-match"),
                    // @Autowired field.
                    new BeanGraphResponse.Edge("auditComponent", "orderService",
                            "type-match"),
                    // Explicit bean-definition constructor reference.
                    new BeanGraphResponse.Edge("legacyComponent", "orderService",
                            "bean-reference"));
            // No self edges, no edges to filtered beans.
            assertThat(graph.edges()).allSatisfy(edge -> {
                assertThat(edge.source()).isNotEqualTo(edge.target());
                assertThat(nodesById).containsKey(edge.target());
            });
        }
    }

    @Test
    void capKeepsControllersAndRepositoriesFirst() {
        try (var context = shopContext()) {
            BeanGraphResponse graph = service(context, endpoints(),
                    GraphTestSupport.props(GraphTestSupport.graph(200, 2))).graph();

            assertThat(graph.truncated()).isTrue();
            assertThat(graph.nodes()).hasSize(2);
            assertThat(graph.nodes().get(0).layer()).isEqualTo("controller");
            assertThat(graph.nodes().get(1).layer()).isEqualTo("repository");
            assertThat(graph.warnings()).anySatisfy(warning ->
                    assertThat(warning).contains("apiscope.graph.max-beans"));
        }
    }

    @Test
    void graphIsCached() {
        try (var context = shopContext()) {
            BeanGraphService service = service(context, endpoints(),
                    GraphTestSupport.props());
            assertThat(service.graph()).isSameAs(service.graph());
        }
    }

    @Test
    void emptyContextYieldsEmptyGraphNotAnError() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.refresh();
            BeanGraphResponse graph = service(context, List.of(),
                    GraphTestSupport.props()).graph();
            assertThat(graph.nodes()).isEmpty();
            assertThat(graph.edges()).isEmpty();
            assertThat(graph.truncated()).isFalse();
        }
    }

    @Test
    void graphBeforeScanCompletesIsNotCached() {
        try (var context = shopContext()) {
            var scanned = new java.util.concurrent.atomic.AtomicBoolean(false);
            var currentEndpoints =
                    new java.util.concurrent.atomic.AtomicReference<List<ApiEndpointMetadata>>(
                            List.of());
            com.apiscope.core.scanner.EndpointRepository repository =
                    new com.apiscope.core.scanner.EndpointRepository() {
                        @Override
                        public List<ApiEndpointMetadata> getScannedEndpoints() {
                            return currentEndpoints.get();
                        }

                        @Override
                        public boolean scanCompleted() {
                            return scanned.get();
                        }
                    };
            MockEnvironment environment = new MockEnvironment()
                    .withProperty("spring.application.name", "shop");
            BeanGraphService service = new BeanGraphService(
                    context, repository, environment, GraphTestSupport.props());

            var before = service.graph();
            assertThat(before.nodes()).allSatisfy(node ->
                    assertThat(node.endpoints()).isEmpty());

            scanned.set(true);
            currentEndpoints.set(endpoints());
            var after = service.graph();
            assertThat(after.nodes()).anySatisfy(node ->
                    assertThat(node.endpoints()).isNotEmpty());
        }
    }

}
