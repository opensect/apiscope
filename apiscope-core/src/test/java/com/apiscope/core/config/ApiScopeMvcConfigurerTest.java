package com.apiscope.core.config;

import com.apiscope.core.ratelimit.RateLimiterService;
import org.junit.jupiter.api.Test;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.mvc.ParameterizableViewController;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class ApiScopeMvcConfigurerTest {

    private CorsConfiguration corsConfig(List<String> allowedOrigins) {
        ApiScopeProperties properties = new ApiScopeProperties(
                true,
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(allowedOrigins), null);
        ApiScopeMvcConfigurer configurer =
                new ApiScopeMvcConfigurer(properties, mock(RateLimiterService.class));
        CorsRegistry registry = new CorsRegistry();
        configurer.addCorsMappings(registry);
        // getCorsConfigurations() is protected; read it reflectively.
        try {
            var method = CorsRegistry.class.getDeclaredMethod("getCorsConfigurations");
            method.setAccessible(true);
            @SuppressWarnings("unchecked")
            var configurations = (java.util.Map<String, CorsConfiguration>)
                    method.invoke(registry);
            return configurations.get("/apiscope/api/**");
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    @Test
    void defaultCorsIsSameOriginOnly() {
        CorsConfiguration config = corsConfig(List.of());

        assertThat(config.getAllowedOrigins()).isNullOrEmpty();
        assertThat(config.getAllowCredentials()).isFalse();
    }

    @Test
    void explicitAllowlistIsHonouredWithoutWildcardOrCredentials() {
        CorsConfiguration config = corsConfig(List.of("http://localhost:5173", "*"));

        assertThat(config.getAllowedOrigins())
                .containsExactly("http://localhost:5173");
        assertThat(config.getAllowCredentials()).isFalse();
        assertThat(config.getAllowedHeaders())
                .contains("Content-Type", "Authorization", "X-ApiScope-Admin-Token")
                .doesNotContain("*");
    }

    @Test
    void rootAndLegacyAliasRedirectToUi() throws Exception {
        ApiScopeProperties properties = new ApiScopeProperties(
                true,
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of()), null);
        ApiScopeMvcConfigurer configurer =
                new ApiScopeMvcConfigurer(properties, mock(RateLimiterService.class));
        ViewControllerRegistry registry = new ViewControllerRegistry(
                new org.springframework.context.support.GenericApplicationContext());
        configurer.addViewControllers(registry);

        var field = ViewControllerRegistry.class.getDeclaredField("registrations");
        field.setAccessible(true);
        java.util.Map<String, String> views = new java.util.LinkedHashMap<>();
        for (Object registration : (List<?>) field.get(registry)) {
            var urlPath = registration.getClass().getDeclaredMethod("getUrlPath");
            urlPath.setAccessible(true);
            var viewController =
                    registration.getClass().getDeclaredMethod("getViewController");
            viewController.setAccessible(true);
            ParameterizableViewController controller =
                    (ParameterizableViewController) viewController.invoke(registration);
            views.put((String) urlPath.invoke(registration), controller.getViewName());
        }
        // Redirects land on /apiscope/ (trailing slash so the relative
        // ./assets/* URLs in index.html resolve), where security headers
        // apply. Redirect view names are context-relative.
        assertThat(views).containsEntry("/", "redirect:/apiscope/")
                .containsEntry("/apiscope", "redirect:/apiscope/")
                .containsEntry("/apiscope/", "forward:/apiscope/index.html");
    }

    @Test
    void rootRedirectCanBeDisabled() throws Exception {
        ApiScopeProperties properties = new ApiScopeProperties(
                true,
                new ApiScopeProperties.RateLimit(true, 20, List.of()),
                new ApiScopeProperties.Cors(List.of()), null,
                ApiScopeProperties.AiService.defaults(),
                ApiScopeProperties.Tracing.defaults(), List.of(), null,
                ApiScopeProperties.Index.defaults(),
                ApiScopeProperties.Security.defaults(),
                ApiScopeProperties.Graph.defaults(),
                new ApiScopeProperties.Ui(false));
        ApiScopeMvcConfigurer configurer =
                new ApiScopeMvcConfigurer(properties,
                        mock(RateLimiterService.class));
        ViewControllerRegistry registry = new ViewControllerRegistry(
                new org.springframework.context.support
                        .GenericApplicationContext());
        configurer.addViewControllers(registry);

        var field = ViewControllerRegistry.class
                .getDeclaredField("registrations");
        field.setAccessible(true);
        java.util.Set<String> paths = new java.util.HashSet<>();
        for (Object registration : (List<?>) field.get(registry)) {
            var urlPath = registration.getClass()
                    .getDeclaredMethod("getUrlPath");
            urlPath.setAccessible(true);
            paths.add((String) urlPath.invoke(registration));
        }
        // Host app owns /; the UI alias still works.
        assertThat(paths).doesNotContain("/")
                .contains("/apiscope", "/apiscope/");
    }
}
