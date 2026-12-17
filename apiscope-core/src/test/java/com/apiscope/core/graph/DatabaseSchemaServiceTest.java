package com.apiscope.core.graph;

import com.example.shop.ShopFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.mock.env.MockEnvironment;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Schema extraction is reflection-only, so tests drive it with plain
 * fake metamodel objects whose method names mirror the JPA metamodel
 * API — no JPA runtime needed.
 */
class DatabaseSchemaServiceTest {

    // ---- fake JPA metamodel (method names mirror jakarta.persistence) ----

    public static class FakeMetamodel {
        private final List<FakeEntity> entities;

        FakeMetamodel(List<FakeEntity> entities) {
            this.entities = entities;
        }

        public List<FakeEntity> getEntities() {
            return entities;
        }
    }

    public static class FakeEntity {
        private final String name;
        private final Class<?> javaType;
        private final List<FakeAttribute> attributes;

        FakeEntity(String name, Class<?> javaType, List<FakeAttribute> attributes) {
            this.name = name;
            this.javaType = javaType;
            this.attributes = attributes;
        }

        public String getName() { return name; }
        public Class<?> getJavaType() { return javaType; }
        public List<FakeAttribute> getAttributes() { return attributes; }
    }

    public static class FakeElementType {
        private final Class<?> javaType;

        FakeElementType(Class<?> javaType) {
            this.javaType = javaType;
        }

        public Class<?> getJavaType() { return javaType; }
    }

    public static class FakeAttribute {
        private final String name;
        private final Class<?> javaType;
        private final String persistentAttributeType;
        private final boolean association;
        private final boolean collection;
        private final boolean id;
        private final boolean optional;
        private final Class<?> elementType;

        private FakeAttribute(String name, Class<?> javaType, String type,
                              boolean association, boolean collection,
                              boolean id, boolean optional, Class<?> elementType) {
            this.name = name;
            this.javaType = javaType;
            this.persistentAttributeType = type;
            this.association = association;
            this.collection = collection;
            this.id = id;
            this.optional = optional;
            this.elementType = elementType;
        }

        static FakeAttribute singular(String name, Class<?> type,
                                      boolean id, boolean optional) {
            return new FakeAttribute(name, type, "BASIC", false, false,
                    id, optional, null);
        }

        static FakeAttribute association(String name, Class<?> type, String kind,
                                         Class<?> elementType) {
            boolean collection = elementType != null;
            return new FakeAttribute(name, type, kind, true, collection,
                    false, true, elementType);
        }

        public String getName() { return name; }
        public Class<?> getJavaType() { return javaType; }
        public String getPersistentAttributeType() { return persistentAttributeType; }
        public boolean isAssociation() { return association; }
        public boolean isCollection() { return collection; }
        public boolean isId() { return id; }
        public boolean isOptional() { return optional; }
        public FakeElementType getElementType() {
            return elementType == null ? null : new FakeElementType(elementType);
        }
    }

    private FakeMetamodel metamodel() {
        FakeEntity order = new FakeEntity("Order", ShopFixtures.Order.class, List.of(
                FakeAttribute.singular("id", Long.class, true, false),
                FakeAttribute.singular("customerEmail", String.class, false, true),
                FakeAttribute.singular("total", BigDecimal.class, false, true),
                FakeAttribute.association("customer", ShopFixtures.Customer.class,
                        "MANY_TO_ONE", null),
                FakeAttribute.association("lines", List.class,
                        "ONE_TO_MANY", ShopFixtures.OrderLine.class)));
        FakeEntity customer = new FakeEntity("Customer", ShopFixtures.Customer.class,
                List.of(
                        FakeAttribute.singular("id", Long.class, true, false),
                        FakeAttribute.singular("name", String.class, false, false),
                        FakeAttribute.association("orders", List.class,
                                "ONE_TO_MANY", ShopFixtures.Order.class)));
        FakeEntity orderLine = new FakeEntity("OrderLine",
                ShopFixtures.OrderLine.class, List.of(
                        FakeAttribute.singular("id", Long.class, true, false),
                        FakeAttribute.singular("quantity", int.class, false, false)));
        return new FakeMetamodel(List.of(order, customer, orderLine));
    }

    private BeanGraphService shopBeanGraph(AnnotationConfigApplicationContext context) {
        var endpoints = List.of(
                GraphTestSupport.endpoint("shop", "GET", "/api/orders",
                        "OrderController", "com.example.shop"),
                GraphTestSupport.endpoint("shop", "POST", "/api/orders",
                        "OrderController", "com.example.shop"));
        MockEnvironment environment = new MockEnvironment()
                .withProperty("spring.application.name", "shop");
        return new BeanGraphService(context, () -> endpoints, environment,
                GraphTestSupport.props());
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
    void extractsTablesColumnsRelationsAndInferredEndpoints() {
        try (var context = shopContext()) {
            DatabaseSchemaService service = new DatabaseSchemaService(
                    this::metamodel, shopBeanGraph(context), GraphTestSupport.props());

            DatabaseSchemaResponse schema = service.schema();

            assertThat(schema.available()).isTrue();
            assertThat(schema.truncated()).isFalse();
            assertThat(schema.tables()).extracting(DatabaseSchemaResponse.Table::name)
                    .containsExactlyInAnyOrder("orders", "Customer", "OrderLine");

            var orders = schema.tables().stream()
                    .filter(table -> table.name().equals("orders"))
                    .findFirst().orElseThrow();
            assertThat(orders.entityName()).isEqualTo("Order");
            assertThat(orders.entityClassName())
                    .isEqualTo(ShopFixtures.Order.class.getName());

            // @Column details are read reflectively; id sorts first.
            assertThat(orders.columns().get(0).name()).isEqualTo("id");
            assertThat(orders.columns().get(0).columnName()).isEqualTo("order_id");
            assertThat(orders.columns().get(0).id()).isTrue();
            assertThat(orders.columns().get(0).nullable()).isFalse();
            var email = orders.columns().stream()
                    .filter(column -> column.name().equals("customerEmail"))
                    .findFirst().orElseThrow();
            assertThat(email.columnName()).isEqualTo("customer_email");
            assertThat(email.unique()).isTrue();
            assertThat(email.length()).isEqualTo(120);
            assertThat(email.type()).isEqualTo("String");
            var total = orders.columns().stream()
                    .filter(column -> column.name().equals("total"))
                    .findFirst().orElseThrow();
            assertThat(total.columnName()).isEqualTo("total");
            assertThat(total.length()).isNull();
            assertThat(total.type()).isEqualTo("BigDecimal");

            assertThat(orders.relations()).containsExactlyInAnyOrder(
                    new DatabaseSchemaResponse.Relation(
                            "customer", "many-to-one", "Customer", "Customer"),
                    new DatabaseSchemaResponse.Relation(
                            "lines", "one-to-many", "OrderLine", "OrderLine"));

            // Inferred: OrderRepository -> OrderService -> OrderController.
            assertThat(orders.linkedEndpoints()).containsExactlyInAnyOrder(
                    new DatabaseSchemaResponse.LinkedEndpoint("GET", "/api/orders",
                            "OrderController", "orderRepository", true),
                    new DatabaseSchemaResponse.LinkedEndpoint("POST", "/api/orders",
                            "OrderController", "orderRepository", true));

            // CustomerRepository exists but no controller reaches it.
            var customer = schema.tables().stream()
                    .filter(table -> table.name().equals("Customer"))
                    .findFirst().orElseThrow();
            assertThat(customer.linkedEndpoints()).isEmpty();
            assertThat(customer.relations()).containsExactly(
                    new DatabaseSchemaResponse.Relation(
                            "orders", "one-to-many", "orders", "Order"));
        }
    }

    @Test
    void noJpaIsAnHonestEmptyState() {
        try (var context = shopContext()) {
            // Real lookup path: no EntityManagerFactory bean exists.
            DatabaseSchemaService service = new DatabaseSchemaService(
                    context, shopBeanGraph(context), GraphTestSupport.props());

            DatabaseSchemaResponse schema = service.schema();

            assertThat(schema.available()).isFalse();
            assertThat(schema.reason()).contains("EntityManagerFactory");
            assertThat(schema.tables()).isEmpty();
        }
    }

    @Test
    void tableCapSetsTruncatedFlag() {
        try (var context = shopContext()) {
            DatabaseSchemaService service = new DatabaseSchemaService(
                    this::metamodel, shopBeanGraph(context),
                    GraphTestSupport.props(GraphTestSupport.graph(2, 300)));

            DatabaseSchemaResponse schema = service.schema();

            assertThat(schema.truncated()).isTrue();
            assertThat(schema.tables()).hasSize(2);
            assertThat(schema.warnings()).anySatisfy(warning ->
                    assertThat(warning).contains("apiscope.graph.max-nodes"));
        }
    }

    @Test
    void noJpaResultIsNotCachedForever() {
        try (var context = shopContext()) {
            var metamodel = new java.util.concurrent.atomic.AtomicReference<>();
            DatabaseSchemaService service = new DatabaseSchemaService(
                    metamodel::get, shopBeanGraph(context), GraphTestSupport.props());

            assertThat(service.schema().available()).isFalse();

            // A factory appearing later is picked up on the next request.
            metamodel.set(metamodel());
            assertThat(service.schema().available()).isTrue();
            assertThat(service.schema().tables()).isNotEmpty();
        }
    }

}
