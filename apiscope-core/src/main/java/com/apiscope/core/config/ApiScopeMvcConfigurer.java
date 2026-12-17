package com.apiscope.core.config;

import com.apiscope.core.ratelimit.RateLimitInterceptor;
import com.apiscope.core.ratelimit.RateLimiterService;
import com.apiscope.core.security.ProtectedEndpointInterceptor;
import com.apiscope.core.security.ProtectedEndpoints;
import com.apiscope.core.security.ProtectionSettings;
import com.apiscope.core.security.ProtectionStartupWarnings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * MVC configuration: registers the default-protection and rate-limit
 * interceptors, UI view controllers, and CORS rules for all
 * {@code /apiscope/api/**} endpoints.
 *
 * <p>Protection runs first and covers only the four mutating/costly
 * endpoints ({@link ProtectedEndpoints}); read-only endpoints keep their
 * existing behaviour. The startup warning for a genuinely unprotected
 * opt-out configuration is emitted here, once.</p>
 */
@Configuration
public class ApiScopeMvcConfigurer implements WebMvcConfigurer {

    private static final Logger log = LoggerFactory.getLogger(ApiScopeMvcConfigurer.class);

    private final ApiScopeProperties properties;
    private final RateLimiterService rateLimiterService;
    private final ProtectionSettings protectionSettings;

    @Autowired
    public ApiScopeMvcConfigurer(ApiScopeProperties properties,
                                    RateLimiterService rateLimiterService,
                                    @Value("${apiscope.flow.allow-remote-access:false}")
                                    boolean allowRemoteAccess) {
        this.properties         = properties;
        this.rateLimiterService = rateLimiterService;
        this.protectionSettings = ProtectionSettings.from(properties, allowRemoteAccess);
        ProtectionStartupWarnings.logWarnings(log, protectionSettings);
    }

    /** Compatibility constructor: execute endpoints keep the protected default. */
    public ApiScopeMvcConfigurer(ApiScopeProperties properties,
                                    RateLimiterService rateLimiterService) {
        this(properties, rateLimiterService, false);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // Registered for the whole API surface (the interceptor itself
        // decides which calls are protected): exact-path patterns could
        // miss encoded/semicolon variants that Spring still routes to a
        // protected controller, and the peer-token check on
        // GET /apiscope/api/endpoints lives in the same interceptor.
        registry.addInterceptor(new ProtectedEndpointInterceptor(protectionSettings))
                .addPathPatterns("/apiscope/api/**");
        registry.addInterceptor(new RateLimitInterceptor(
                        rateLimiterService, properties.rateLimit().trustedProxies()))
                .addPathPatterns("/apiscope/api/**")
                .excludePathPatterns(
                        "/apiscope/api/endpoints",
                        "/apiscope/api/endpoint-metrics",
                        // /status is read-only and cheap, and the UI polls it
                        // to show health — rate-limiting it would make a
                        // healthy backend look down.
                        "/apiscope/api/status",
                        // Graph views are read-only and served from cached
                        // graphs / in-memory buckets; the UI polls them for
                        // live refresh, so they are not rate-limited either.
                        "/apiscope/api/graph/**"
                        // /admin/reindex is deliberately NOT excluded: it is the
                        // most expensive endpoint and must stay rate-limited.
                );
    }

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        // Redirect (not forward) so the browser lands on /apiscope/, where
        // the security-headers filter applies; a forward would serve the
        // UI at "/" without those headers. The trailing slash matters:
        // index.html loads ./assets/* relatively, which only resolves
        // under /apiscope/ (bare /apiscope would resolve to /assets/*).
        // "redirect:/..." view names are context-relative in Spring MVC,
        // so this also works under a servlet context path (/ctx/apiscope/).
        registry.addViewController("/").setViewName("redirect:/apiscope/");
        registry.addViewController("/apiscope").setViewName(
                "redirect:/apiscope/");
        registry.addViewController("/apiscope/").setViewName(
                "forward:/apiscope/index.html");
        // Deprecated pre-rename UI path, kept as a trivial alias. The old
        // /agentic-docs/api/** REST base is NOT aliased — use /apiscope/api/**.
        registry.addViewController("/agentic-docs").setViewName(
                "redirect:/apiscope/");
        registry.addViewController("/agentic-docs/").setViewName(
                "redirect:/apiscope/");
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
                        ProtectedEndpoints.ADMIN_TOKEN_HEADER)
                .allowCredentials(false)
                .maxAge(3600);
    }
}
