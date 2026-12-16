package com.example.shop;

import jakarta.persistence.Column;
import jakarta.persistence.Table;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.data.repository.Repository;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.RestController;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.util.List;

/**
 * Fixture "host application" beans for graph tests. They live outside
 * {@code com.apiscope} on purpose: APIScope's own package is filtered
 * out of the bean graph as framework, exactly like Spring's.
 */
public final class ShopFixtures {

    private ShopFixtures() {}

    @Table(name = "orders")
    public static class Order {
        @Column(name = "order_id", nullable = false)
        private Long id;
        @Column(name = "customer_email", unique = true, length = 120)
        private String customerEmail;
        private BigDecimal total;
        private Customer customer;
        private List<OrderLine> lines;
    }

    public static class Customer {
        private Long id;
        private String name;
        private List<Order> orders;
    }

    public static class OrderLine {
        private Long id;
        private int quantity;
    }

    /** Spring Data-style repository (generic entity type is the link). */
    public interface OrderRepository extends Repository<Order, Long> {
    }

    public interface CustomerRepository extends Repository<Customer, Long> {
    }

    @Service("orderService")
    public static class OrderService {
        private final OrderRepository orderRepository;

        public OrderService(OrderRepository orderRepository) {
            this.orderRepository = orderRepository;
        }
    }

    @RestController("orderController")
    public static class OrderController {
        private final OrderService orderService;

        public OrderController(OrderService orderService) {
            this.orderService = orderService;
        }
    }

    @Component("auditComponent")
    public static class AuditComponent {
        @Autowired
        private OrderService orderService;
    }

    /** No stereotype, no injection annotation: definition references only. */
    public static class LegacyComponent {
        private Object collaborator;

        public LegacyComponent(Object collaborator) {
            this.collaborator = collaborator;
        }

        public void setCollaborator(Object collaborator) {
            this.collaborator = collaborator;
        }
    }

    @Service
    public interface GreetingService {
        String greet();
    }

    public static class GreetingServiceImpl implements GreetingService {
        @Override
        public String greet() {
            return "hello";
        }
    }

    @Configuration
    public static class ShopConfig {

        @Bean
        public OrderRepository orderRepository() {
            return proxy(OrderRepository.class);
        }

        @Bean
        public CustomerRepository customerRepository() {
            return proxy(CustomerRepository.class);
        }

        /** JDK proxy bean: the graph should show the interface. */
        @Bean
        public GreetingService greetingService() {
            return proxy(GreetingService.class);
        }

        /** Framework bean: must never appear in the graph. */
        @Bean
        public StandardEnvironment frameworkEnvironment() {
            return new StandardEnvironment();
        }

        /** JDK bean: must never appear in the graph. */
        @Bean
        public String applicationLabel() {
            return "shop";
        }

        private static <T> T proxy(Class<T> iface) {
            Object proxy = Proxy.newProxyInstance(
                    ShopFixtures.class.getClassLoader(),
                    new Class<?>[]{iface},
                    (p, method, args) -> {
                        throw new UnsupportedOperationException(method.getName());
                    });
            return iface.cast(proxy);
        }
    }
}
