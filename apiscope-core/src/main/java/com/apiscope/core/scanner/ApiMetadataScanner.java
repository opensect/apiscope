package com.apiscope.core.scanner;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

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
            @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping handlerMapping,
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
        if (!scanned.compareAndSet(false, true)) return;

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
                                    params.cookieParams()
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
        // ResponseEntity<List<User>> -> List<User> (not "User").
        if (("ResponseEntity".equals(returnType.getSimpleName())
                || "Optional".equals(returnType.getSimpleName()))
                && genericReturnType instanceof ParameterizedType pt
                && pt.getActualTypeArguments().length > 0) {
            return renderType(pt.getActualTypeArguments()[0]);
        }
        return renderType(genericReturnType);
    }

    /** Renders a type with generics, e.g. {@code Map<String, List<User>>}, {@code String[]}. */
    private static String renderType(Type type) {
        if (type instanceof Class<?> clazz) {
            if (clazz.isArray()) return renderType(clazz.getComponentType()) + "[]";
            return clazz.getSimpleName();
        }
        if (type instanceof ParameterizedType pt) {
            String args = Arrays.stream(pt.getActualTypeArguments())
                    .map(ApiMetadataScanner::renderType)
                    .collect(Collectors.joining(", "));
            return renderType(pt.getRawType()) + "<" + args + ">";
        }
        if (type instanceof WildcardType wildcard) {
            Type[] lowerBounds = wildcard.getLowerBounds();
            if (lowerBounds.length > 0 && lowerBounds[0] != Object.class) {
                return "? super " + renderType(lowerBounds[0]);
            }
            Type[] upperBounds = wildcard.getUpperBounds();
            if (upperBounds.length > 0 && upperBounds[0] != Object.class) {
                return "? extends " + renderType(upperBounds[0]);
            }
            return "?";
        }
        if (type instanceof TypeVariable<?> variable) {
            return variable.getName();
        }
        if (type instanceof GenericArrayType array) {
            return renderType(array.getGenericComponentType()) + "[]";
        }
        return type.getTypeName();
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
