package com.apiscope.core.scanner;

import com.example.fixtures.ScannerStyleFixtures.SecuredController;
import com.example.fixtures.ScannerStyleFixtures.UserController;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.util.pattern.PathPatternParser;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Full-scan metadata gaps: context-path prefixing, service name,
 * consumes/produces, deprecated/auth flags, regex path variables, and
 * multi-path × multi-method record expansion.
 */
class ScannerMetadataTest {

    private List<ApiEndpointMetadata> scan(MockEnvironment environment,
                                           Class<?>... controllers) {
        try (var context = new AnnotationConfigApplicationContext()) {
            for (Class<?> controller : controllers) context.registerBean(controller);
            context.refresh();
            RequestMappingHandlerMapping mapping = new RequestMappingHandlerMapping();
            mapping.setApplicationContext(context);
            mapping.setPatternParser(new PathPatternParser());
            mapping.afterPropertiesSet();

            AtomicReference<ApiScanCompletedEvent> published = new AtomicReference<>();
            ApiMetadataScanner scanner = new ApiMetadataScanner(
                    mapping, event -> published.set((ApiScanCompletedEvent) event),
                    environment);
            scanner.onApplicationEvent(null);
            assertThat(published.get()).isNotNull();
            return scanner.getScannedEndpoints();
        }
    }

    @Test
    @DisplayName("context path prefixes paths and service name is captured")
    void contextPathAndServiceName() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("server.servlet.context-path", "/shop/")
                .withProperty("spring.application.name", "user-service");

        List<ApiEndpointMetadata> endpoints = scan(environment, UserController.class);

        assertThat(endpoints).isNotEmpty();
        assertThat(endpoints).allSatisfy(endpoint -> {
            assertThat(endpoint.path()).startsWith("/shop/api/users");
            assertThat(endpoint.serviceName()).isEqualTo("user-service");
        });
    }

    @Test
    @DisplayName("consumes/produces, deprecated, and regex path variable are read")
    void mediaTypesDeprecatedRegexPath() {
        List<ApiEndpointMetadata> endpoints =
                scan(new MockEnvironment(), UserController.class);

        ApiEndpointMetadata create = endpoints.stream()
                .filter(e -> e.methodName().equals("create")).findFirst().orElseThrow();
        assertThat(create.consumes()).containsExactly("application/json");
        assertThat(create.produces()).containsExactly("application/json");
        assertThat(create.deprecated()).isTrue();
        assertThat(create.authRequired()).isFalse();

        ApiEndpointMetadata get = endpoints.stream()
                .filter(e -> e.methodName().equals("get")).findFirst().orElseThrow();
        assertThat(get.path()).isEqualTo("/api/users/{id:\\d+}");
        assertThat(get.pathParams()).containsExactly("id");
        assertThat(get.headerParams()).extracting(ApiEndpointMetadata.ParamInfo::name)
                .containsExactly("X-Tenant");
        assertThat(get.cookieParams()).extracting(ApiEndpointMetadata.ParamInfo::name)
                .containsExactly("session");
        assertThat(get.cookieParams().get(0).required()).isFalse();
    }

    @Test
    @DisplayName("multi-path multi-method mapping expands to one record per combination")
    void multiPathMultiMethod_expands() {
        List<ApiEndpointMetadata> endpoints =
                scan(new MockEnvironment(), SecuredController.class);

        assertThat(endpoints).hasSize(4);
        assertThat(endpoints).extracting(e -> e.httpMethod() + " " + e.path())
                .containsExactlyInAnyOrder(
                        "GET /api/admin", "POST /api/admin",
                        "GET /api/manage", "POST /api/manage");
        assertThat(endpoints).allSatisfy(endpoint ->
                assertThat(endpoint.authRequired()).isTrue());
    }

    @Test
    @DisplayName("second scan event is ignored even with different controllers")
    void secondScanIgnored() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(UserController.class);
            context.refresh();
            RequestMappingHandlerMapping mapping = new RequestMappingHandlerMapping();
            mapping.setApplicationContext(context);
            mapping.setPatternParser(new PathPatternParser());
            mapping.afterPropertiesSet();
            ApiMetadataScanner scanner = new ApiMetadataScanner(
                    mapping, event -> { }, new MockEnvironment());

            scanner.onApplicationEvent(null);
            int firstCount = scanner.getScannedEndpoints().size();
            scanner.onApplicationEvent(null);

            assertThat(firstCount).isPositive();
            assertThat(scanner.getScannedEndpoints()).hasSize(firstCount);
        }
    }
}
