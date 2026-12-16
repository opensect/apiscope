package com.apiscope.core.config;

import com.apiscope.core.chat.ApiScopeChatController;
import com.apiscope.core.ratelimit.RateLimitInterceptor;
import com.apiscope.core.ratelimit.RateLimiterService;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * MVC configuration: registers the rate-limit interceptor, UI view controllers,
 * and CORS rules for all {@code /apiscope/api/**} endpoints.
 */
@Configuration
public class ApiScopeMvcConfigurer implements WebMvcConfigurer {

    private final ApiScopeProperties properties;
    private final RateLimiterService rateLimiterService;

    public ApiScopeMvcConfigurer(ApiScopeProperties properties,
                                    RateLimiterService rateLimiterService) {
        this.properties       = properties;
        this.rateLimiterService = rateLimiterService;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new RateLimitInterceptor(
                        rateLimiterService, properties.rateLimit().trustedProxies()))
                .addPathPatterns("/apiscope/api/**")
                .excludePathPatterns(
                        "/apiscope/api/endpoints",
                        "/apiscope/api/endpoint-metrics",
                        // /status is read-only and cheap, and the UI polls it
                        // to show health — rate-limiting it would make a
                        // healthy backend look down.
                        "/apiscope/api/status"
                        // /admin/reindex is deliberately NOT excluded: it is the
                        // most expensive endpoint and must stay rate-limited.
                );
    }

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addViewController("/").setViewName(
                "forward:/apiscope/index.html");
        registry.addViewController("/apiscope").setViewName(
                "forward:/apiscope/index.html");
        registry.addViewController("/apiscope/").setViewName(
                "forward:/apiscope/index.html");
        // Deprecated pre-rename UI path, kept as a trivial alias. The old
        // /agentic-docs/api/** REST base is NOT aliased — use /apiscope/api/**.
        registry.addViewController("/agentic-docs").setViewName(
                "forward:/apiscope/index.html");
        registry.addViewController("/agentic-docs/").setViewName(
                "forward:/apiscope/index.html");
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        // Same-origin by default: the bundled UI is served by this app, so
        // no CORS grant is needed. Cross-origin access happens only for
        // origins explicitly listed in apiscope.cors.allowed-origins (for
        // example a Vite dev server). A "*" entry is ignored rather than
        // honoured, and credentials are never allowed.
        String[] origins = properties.cors().allowedOrigins().stream()
                .filter(origin -> origin != null && !origin.isBlank()
                        && !"*".equals(origin.trim()))
                .map(String::trim)
                .toArray(String[]::new);
        registry.addMapping("/apiscope/api/**")
                .allowedOrigins(origins)
                .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
                .allowedHeaders("Content-Type", "Authorization",
                        ApiScopeChatController.ADMIN_TOKEN_HEADER)
                .allowCredentials(false)
                .maxAge(3600);
    }
}
