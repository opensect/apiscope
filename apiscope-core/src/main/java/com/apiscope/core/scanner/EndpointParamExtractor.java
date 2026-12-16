package com.apiscope.core.scanner;

import com.apiscope.core.scanner.ApiEndpointMetadata.ParamInfo;
import com.apiscope.core.scanner.ApiEndpointMetadata.RequestBodyField;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.MethodParameter;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ValueConstants;
import org.springframework.web.method.HandlerMethod;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts parameter metadata from a handler method: path/query/header/
 * cookie params, request body (including {@code @ModelAttribute} DTOs,
 * multipart files and {@code @RequestPart}), with names resolved from
 * annotation values, then compiled parameter names, then interface/base
 * class declarations for inherited mappings.
 */
final class EndpointParamExtractor {

    private static final Pattern PATH_TOKEN = Pattern.compile("\\{([^}:]+)(?::[^}]+)?}");

    private EndpointParamExtractor() {}

    record Params(List<String> pathParams,
                  List<String> requiredQueryParams,
                  List<String> optionalQueryParams,
                  List<ParamInfo> headerParams,
                  List<ParamInfo> cookieParams,
                  String requestBodyType,
                  List<RequestBodyField> requestBodyFields) {}

    static Params extract(HandlerMethod hm, String path) {
        List<String> pathParams = new ArrayList<>();
        List<String> requiredQuery = new ArrayList<>();
        List<String> optionalQuery = new ArrayList<>();
        List<ParamInfo> headers = new ArrayList<>();
        List<ParamInfo> cookies = new ArrayList<>();
        String bodyType = null;
        List<RequestBodyField> bodyFields = List.of();

        for (MethodParameter mp : hm.getMethodParameters()) {
            Annotation[] annotations = annotationsOf(hm, mp);
            PathVariable pathVariable = find(annotations, PathVariable.class);
            RequestParam requestParam = find(annotations, RequestParam.class);
            RequestHeader requestHeader = find(annotations, RequestHeader.class);
            CookieValue cookieValue = find(annotations, CookieValue.class);
            RequestBody requestBody = find(annotations, RequestBody.class);
            ModelAttribute modelAttribute = find(annotations, ModelAttribute.class);
            RequestPart requestPart = find(annotations, RequestPart.class);

            if (pathVariable != null) {
                pathParams.add(resolveName(mp, pathVariable.value(), pathVariable.name()));
            } else if (requestHeader != null) {
                headers.add(new ParamInfo(
                        resolveName(mp, requestHeader.value(), requestHeader.name()),
                        isRequired(requestHeader.required(), requestHeader.defaultValue(), mp)));
            } else if (cookieValue != null) {
                cookies.add(new ParamInfo(
                        resolveName(mp, cookieValue.value(), cookieValue.name()),
                        isRequired(cookieValue.required(), cookieValue.defaultValue(), mp)));
            } else if (requestBody != null || modelAttribute != null || requestPart != null) {
                bodyType = RequestBodyFieldExtractor.renderType(mp.getGenericParameterType());
                bodyFields = RequestBodyFieldExtractor.extract(mp.getGenericParameterType());
            } else if (isMultipartFile(mp)) {
                bodyType = "multipart/form-data";
                bodyFields = appendField(bodyFields, new RequestBodyField(
                        resolveName(mp, requestParam != null ? requestParam.value() : "",
                                requestParam != null ? requestParam.name() : ""),
                        "MultipartFile", List.of(),
                        requestParam == null || requestParam.required(), List.of()));
            } else if (requestParam != null) {
                String name = resolveName(mp, requestParam.value(), requestParam.name());
                if (isRequired(requestParam.required(), requestParam.defaultValue(), mp)) {
                    requiredQuery.add(name);
                } else {
                    optionalQuery.add(name);
                }
            }
        }

        // Path template tokens (including regex vars like {id:\d+}) are
        // authoritative even when the parameter carries no annotation.
        Set<String> mergedPathParams = new LinkedHashSet<>(pathParams);
        Matcher matcher = PATH_TOKEN.matcher(path == null ? "" : path);
        while (matcher.find()) mergedPathParams.add(matcher.group(1));

        return new Params(List.copyOf(mergedPathParams), List.copyOf(requiredQuery),
                List.copyOf(optionalQuery), List.copyOf(headers), List.copyOf(cookies),
                bodyType, bodyFields);
    }

    private static List<RequestBodyField> appendField(List<RequestBodyField> fields,
                                                      RequestBodyField field) {
        List<RequestBodyField> result = new ArrayList<>(fields);
        result.add(field);
        return List.copyOf(result);
    }

    private static boolean isMultipartFile(MethodParameter mp) {
        String type = mp.getParameterType().getName();
        return type.equals("org.springframework.web.multipart.MultipartFile")
                || type.equals("jakarta.servlet.http.Part")
                || type.equals("javax.servlet.http.Part");
    }

    private static boolean isRequired(boolean required, String defaultValue, MethodParameter mp) {
        if (!required || !ValueConstants.DEFAULT_NONE.equals(defaultValue)) return false;
        if (mp.getParameterType() == Optional.class) return false;
        return Arrays.stream(mp.getParameterAnnotations())
                .map(Annotation::annotationType)
                .noneMatch(type -> "Nullable".equals(type.getSimpleName()));
    }

    private static String resolveName(MethodParameter mp, String value, String name) {
        if (value != null && !value.isBlank()) return value;
        if (name != null && !name.isBlank()) return name;
        mp.initParameterNameDiscovery(new DefaultParameterNameDiscoverer());
        String discovered = mp.getParameterName();
        return discovered != null ? discovered : "param" + mp.getParameterIndex();
    }

    /**
     * Parameter annotations, falling back to the same method declared on an
     * interface or base class (inherited mappings often annotate there).
     */
    private static Annotation[] annotationsOf(HandlerMethod hm, MethodParameter mp) {
        Annotation[] direct = mp.getParameterAnnotations();
        if (direct.length > 0) return direct;
        Method method = hm.getMethod();
        List<Class<?>> hierarchy = new ArrayList<>();
        for (Class<?> type = hm.getBeanType(); type != null; type = type.getSuperclass()) {
            hierarchy.add(type);
            hierarchy.addAll(Arrays.asList(type.getInterfaces()));
        }
        for (Class<?> type : hierarchy) {
            try {
                Method declared = type.getDeclaredMethod(
                        method.getName(), method.getParameterTypes());
                Annotation[] annotations =
                        declared.getParameterAnnotations()[mp.getParameterIndex()];
                if (annotations.length > 0) return annotations;
            } catch (NoSuchMethodException | IndexOutOfBoundsException ignored) {
                // Keep looking up the hierarchy.
            }
        }
        return direct;
    }

    private static <A extends Annotation> A find(Annotation[] annotations, Class<A> type) {
        for (Annotation annotation : annotations) {
            if (type.isInstance(annotation)) return type.cast(annotation);
        }
        return null;
    }
}
