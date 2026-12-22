package com.apiscope.core.scanner;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Scans REST endpoints on {@link ContextRefreshedEvent} and publishes an
 * {@link ApiScanCompletedEvent} for downstream ingestors. Covers
 * {@code @RestController} and {@code @Controller} + {@code @ResponseBody}
 * (class or method level), composed/meta-annotations and mappings
 * inherited from base classes/interfaces (all resolved by Spring's
 * handler mapping), multiple paths/methods per mapping, and regex path
 * variables. APIScope's own, Actuator and Spring error endpoints are
 * excluded.
 *
 * <p>Without a {@code requestMappingHandlerMapping} bean (a servlet
 * host with no Spring MVC), the scan degrades to an empty endpoint
 * list with one plain warning instead of failing host startup —
 * APIScope must never break the host it is added to.</p>
 *
 * <p>A handler mapped to several paths and/or HTTP methods produces one
 * {@link ApiEndpointMetadata} record per path/method combination. A mapping
 * with no method restriction is reported as {@code ANY}, not GET.
 * {@code endpoint.path} includes {@code server.servlet.context-path} when
 * configured, so displayed paths are the paths clients actually call.</p>
 */
@Component
public class ApiMetadataScanner implements EndpointRepository {

    private static final Logger log = LoggerFactory.getLogger(ApiMetadataScanner.class);

    private static final List<String> INTERNAL_PACKAGES = List.of(
            "com.apiscope.core",
            "com.apiscope.autoconfigure",
            "com.apiscope.flow"
    );

    private final RequestMappingHandlerMapping handlerMapping;
    private final ApplicationEventPublisher eventPublisher;
    private final Environment environment;
    private final AtomicBoolean scanned = new AtomicBoolean(false);
    private volatile List<ApiEndpointMetadata> scannedEndpoints = List.of();

    @Autowired
    public ApiMetadataScanner(
            @Qualifier("requestMappingHandlerMapping")
            ObjectProvider<RequestMappingHandlerMapping> handlerMapping,
            ApplicationEventPublisher eventPublisher,
            Environment environment) {
        // getIfAvailable: absent in a non-MVC servlet host, where the
        // scan degrades to empty (see scan()) instead of the host
        // failing to start on a missing-bean error.
        this(handlerMapping == null ? null
                        : handlerMapping.getIfAvailable(),
                eventPublisher, environment);
    }

    public ApiMetadataScanner(RequestMappingHandlerMapping handlerMapping,
                              ApplicationEventPublisher eventPublisher,
                              Environment environment) {
        this.handlerMapping = handlerMapping;
        this.eventPublisher = eventPublisher;
        this.environment = environment;
    }

    /** Compatibility constructor without environment (no context path/service name). */
    public ApiMetadataScanner(RequestMappingHandlerMapping handlerMapping,
                              ApplicationEventPublisher eventPublisher) {
        this(handlerMapping, eventPublisher, new StandardEnvironment());
    }

    @EventListener(ContextRefreshedEvent.class)
    @Order(1)
    public void onApplicationEvent(ContextRefreshedEvent event) {
        if (scanned.get()) return;
        try {
            scan();
        } catch (Throwable ex) {
            // Never break host startup, and do not mark the scan done:
            // a later context refresh retries instead of the failure
            // poisoning the endpoint list for the life of the app.
            log.warn("[APIScope] Endpoint scan failed ({}); APIScope will "
                    + "retry on the next context refresh. The application "
                    + "itself is unaffected.", ex.getClass().getSimpleName(), ex);
        }
    }

    private synchronized void scan() {
        if (scanned.get()) return;
        if (handlerMapping == null) {
            // Non-MVC host: no handler mapping to scan. Degrade to an
            // empty scan (downstream peer aggregation / document sync
            // still run off the event) and warn once, plainly.
            this.scannedEndpoints = List.of();
            log.warn("[APIScope] No Spring MVC handler mapping was "
                    + "found, so APIScope cannot scan REST endpoints "
                    + "in this application; the endpoint list will be "
                    + "empty. The application itself is unaffected. "
                    + "Add spring-boot-starter-web (Spring MVC) if "
                    + "endpoint scanning is wanted.");
            eventPublisher.publishEvent(
                    new ApiScanCompletedEvent(this, List.of()));
            scanned.set(true);
            return;
        }
        List<ApiEndpointMetadata> endpoints = handlerMapping.getHandlerMethods().entrySet().stream()
                .filter(e -> isApiEndpoint(e.getValue()))
                .flatMap(e -> toMetadata(e.getKey(), e.getValue()).stream())
                // Records are only created for paths the mapping actually
                // declares; a handler whose path cannot be determined yields
                // no record at all. A real endpoint literally mapped to
                // "/unknown" (or to the root "") is kept.
                .filter(e -> e.path() != null)
                .distinct()
                .toList();

        this.scannedEndpoints = List.copyOf(endpoints);
        log.info("[APIScope] Scanned {} REST endpoints.", endpoints.size());
        eventPublisher.publishEvent(new ApiScanCompletedEvent(this, endpoints));
        // Mark scanned only after scan + publish succeeded; a failure
        // leaves the flag unset so a later refresh retries.
        scanned.set(true);
    }

    @Override
    public boolean scanCompleted() {
        return scanned.get();
    }

    @Override
    public List<ApiEndpointMetadata> getScannedEndpoints() {
        return scannedEndpoints;
    }

    // ── Private helpers ───────────────────────────────────────────────────────

    /**
     * REST endpoints of the host app: @RestController, or @Controller with
     * @ResponseBody on the class or the handler method. APIScope's own,
     * Actuator and Spring framework endpoints are excluded.
     */
    static boolean isApiEndpoint(HandlerMethod hm) {
        Class<?> beanType = hm.getBeanType();
        String pkg = beanType.getPackageName();
        if (pkg.startsWith("org.springframework.")) return false;
        // Match on a package dot boundary so host packages that merely share
        // a prefix (e.g. com.apiscope.coretools) are not excluded.
        if (INTERNAL_PACKAGES.stream()
                .anyMatch(internal -> pkg.equals(internal) || pkg.startsWith(internal + "."))) {
            return false;
        }
        if (AnnotatedElementUtils.hasAnnotation(beanType, RestController.class)) return true;
        if (!AnnotatedElementUtils.hasAnnotation(beanType, Controller.class)) return false;
        return AnnotatedElementUtils.hasAnnotation(beanType, ResponseBody.class)
                || AnnotatedElementUtils.hasAnnotation(hm.getMethod(), ResponseBody.class);
    }

    /** One record per path/method combination declared by the mapping. */
    private List<ApiEndpointMetadata> toMetadata(RequestMappingInfo info, HandlerMethod hm) {
        Method method = hm.getMethod();
        String responseType = extractResponseType(hm);
        var responseFields = DtoFieldExtractor.extractResponse(method.getGenericReturnType());
        String description = extractDescription(method);
        boolean deprecated = EndpointAnnotationReader.isDeprecated(hm);
        boolean authRequired = EndpointAnnotationReader.isAuthRequired(hm);
        List<String> consumes = EndpointAnnotationReader.consumes(info);
        List<String> produces = EndpointAnnotationReader.produces(info);
        String serviceName = environment.getProperty("spring.application.name");
        String contextPath = contextPath();

        return extractPaths(info).stream()
                .flatMap(path -> {
                    String fullPath = withContextPath(contextPath, path);
                    var params = EndpointParamExtractor.extract(hm, path);
                    return extractHttpMethods(info).stream()
                            .map(httpMethod -> new ApiEndpointMetadata(
                                    fullPath,
                                    httpMethod,
                                    hm.getBeanType().getSimpleName(),
                                    hm.getBeanType().getPackageName(),
                                    method.getName(),
                                    description,
                                    params.pathParams(),
                                    params.requiredQueryParams(),
                                    params.optionalQueryParams(),
                                    params.requestBodyType(),
                                    params.requestBodyFields(),
                                    responseType,
                                    deprecated,
                                    authRequired,
                                    serviceName,
                                    consumes,
                                    produces,
                                    params.headerParams(),
                                    params.cookieParams(),
                                    responseFields
                            ));
                })
                .toList();
    }

    /** Normalized context path: "" or "/prefix" without trailing slash. */
    private String contextPath() {
        String contextPath = environment.getProperty("server.servlet.context-path", "");
        if (contextPath == null) return "";
        String normalized = contextPath.trim();
        if (normalized.isEmpty() || normalized.equals("/")) return "";
        if (!normalized.startsWith("/")) normalized = "/" + normalized;
        while (normalized.length() > 1 && normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private String withContextPath(String contextPath, String path) {
        if (contextPath.isEmpty() || path == null) return path;
        if (path.equals(contextPath) || path.startsWith(contextPath + "/")) return path;
        return contextPath + (path.startsWith("/") ? path : "/" + path);
    }

    /** All paths declared by the mapping; empty when none can be determined. */
    private List<String> extractPaths(RequestMappingInfo info) {
        var patternValues = info.getPatternValues();
        if (patternValues != null && !patternValues.isEmpty()) {
            return patternValues.stream().sorted().toList();
        }
        var condition = info.getPathPatternsCondition();
        if (condition != null && !condition.getPatterns().isEmpty()) {
            return condition.getPatterns().stream()
                    .map(Object::toString)
                    .sorted()
                    .toList();
        }
        return List.of();
    }

    /** All HTTP methods declared by the mapping; unrestricted means ANY. */
    private List<String> extractHttpMethods(RequestMappingInfo info) {
        var methods = info.getMethodsCondition().getMethods();
        if (methods.isEmpty()) return List.of("ANY");
        return methods.stream().map(method -> method.name()).sorted().toList();
    }

    private String extractResponseType(HandlerMethod hm) {
        Method method = hm.getMethod();
        Class<?> returnType = method.getReturnType();
        if (returnType == void.class || returnType == Void.class) return "void";
        Type genericReturnType = method.getGenericReturnType();
        // Unwrap ResponseEntity<T> to T, rendering T with its generics intact:
        // ResponseEntity<List<User>> -> List<User> (not "User"). Other
        // wrappers keep their name: Page<User> and ApiResponse<User> render
        // as-is, while responseFields carries the extracted schema.
        if (("ResponseEntity".equals(returnType.getSimpleName())
                || "Optional".equals(returnType.getSimpleName()))
                && genericReturnType instanceof ParameterizedType pt
                && pt.getActualTypeArguments().length > 0) {
            return GenericTypes.renderType(pt.getActualTypeArguments()[0]);
        }
        return GenericTypes.renderType(genericReturnType);
    }

    /** Reads @Operation(summary/description) if SpringDoc is present, otherwise converts the method name. */
    @SuppressWarnings("unchecked")
    protected String extractDescription(Method method) {
        try {
            Class<java.lang.annotation.Annotation> opClass =
                    (Class<java.lang.annotation.Annotation>) Class.forName("io.swagger.v3.oas.annotations.Operation");
            java.lang.annotation.Annotation ann = method.getAnnotation(opClass);
            if (ann != null) {
                for (String attr : List.of("summary", "description")) {
                    String val = (String) opClass.getMethod(attr).invoke(ann);
                    if (val != null && !val.isBlank()) return val;
                }
            }
        } catch (Exception ignored) {}
        return camelToSentence(method.getName());
    }

    /** Converts camelCase to a title-cased sentence: {@code "getById"} → {@code "Get By Id"}. */
    private static String camelToSentence(String name) {
        if (name == null || name.isBlank()) return name;
        String spaced = name.replaceAll("([A-Z])", " $1").trim();
        return Character.toUpperCase(spaced.charAt(0)) + spaced.substring(1);
    }
}
