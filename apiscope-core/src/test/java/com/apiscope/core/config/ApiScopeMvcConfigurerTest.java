package com.apiscope.core.config;

import com.apiscope.core.ratelimit.RateLimiterService;
import org.junit.jupiter.api.Test;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class ApiScopeMvcConfigurerTest {

    private CorsConfiguration corsConfig(List<String> allowedOrigins) {
        ApiScopeProperties properties = new ApiScopeProperties(
                true, 5, null, "./apiscope-vector-store.json",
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
}
