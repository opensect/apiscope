package com.apiscope.core.scanner;

import com.example.fixtures.ScannerStyleFixtures.ChildController;
import com.example.fixtures.ScannerStyleFixtures.ComposedController;
import com.example.fixtures.ScannerStyleFixtures.CreateUser;
import com.example.fixtures.ScannerStyleFixtures.LegacyApiController;
import com.example.fixtures.ScannerStyleFixtures.PageController;
import com.example.fixtures.ScannerStyleFixtures.UserController;
import com.apiscope.core.status.ApiScopeStatusController;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.util.pattern.PathPatternParser;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** Controller-style coverage: which handlers count as API endpoints. */
class ApiMetadataScannerStyleTest {

    private HandlerMethod handler(Object bean, String method, Class<?>... params)
            throws Exception {
        return new HandlerMethod(bean, bean.getClass().getDeclaredMethod(method, params));
    }

    @Test
    void restControllerIsApiEndpoint() throws Exception {
        assertThat(ApiMetadataScanner.isApiEndpoint(
                handler(new UserController(), "create", CreateUser.class))).isTrue();
    }

    @Test
    void controllerWithMethodResponseBodyIsApiEndpoint() throws Exception {
        assertThat(ApiMetadataScanner.isApiEndpoint(
                handler(new PageController(), "data"))).isTrue();
    }

    @Test
    void plainControllerViewMethodIsNotApiEndpoint() throws Exception {
        assertThat(ApiMetadataScanner.isApiEndpoint(
                handler(new PageController(), "page"))).isFalse();
    }

    @Test
    void controllerWithClassResponseBodyIsApiEndpoint() throws Exception {
        assertThat(ApiMetadataScanner.isApiEndpoint(
                handler(new LegacyApiController(), "legacy"))).isTrue();
    }

    @Test
    void apiscopeOwnControllerIsNotApiEndpoint() throws Exception {
        // The internal-package exclusion is intentional: APIScope's own
        // endpoints must never be scanned as host APIs (host fixtures live
        // in com.example.fixtures for exactly this reason).
        var own = new ApiScopeStatusController(null, null, null, null, null, null, null);
        assertThat(ApiMetadataScanner.isApiEndpoint(handler(own, "status"))).isFalse();
    }

    @Test
    void deprecatedAnnotationIsRead() throws Exception {
        HandlerMethod hm = handler(new UserController(), "create", CreateUser.class);
        assertThat(EndpointAnnotationReader.isDeprecated(hm)).isTrue();
        assertThat(EndpointAnnotationReader.isAuthRequired(hm)).isFalse();
    }

    @Test
    void handlerMappingResolvesInheritedAndComposedMappings() {
        // Spring's handler mapping is what resolves base-class and
        // composed/meta-annotation mappings; verify both register. It scans
        // controller beans from an ApplicationContext on afterPropertiesSet,
        // so wire a minimal context holding just the two fixture beans.
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(ChildController.class);
            context.registerBean(ComposedController.class);
            context.refresh();

            RequestMappingHandlerMapping mapping = new RequestMappingHandlerMapping();
            mapping.setApplicationContext(context);
            mapping.setPatternParser(new PathPatternParser());
            mapping.afterPropertiesSet();

            var paths = mapping.getHandlerMethods().keySet().stream()
                    .map(RequestMappingInfo::getPatternValues)
                    .flatMap(Set::stream)
                    .toList();
            assertThat(paths).contains("/api/base", "/api/composed");
        }
    }
}
