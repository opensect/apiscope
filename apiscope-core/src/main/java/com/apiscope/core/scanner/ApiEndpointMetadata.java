package com.apiscope.core.scanner;

import java.util.List;

/**
 * Immutable DTO representing a single REST endpoint discovered in the host
 * application. The {@link #toDocumentText()} method produces the
 * structured text sent to the AI service as one endpoint document.
 *
 * <p>Metadata beyond the original fields is additive: {@code deprecated},
 * {@code authRequired} (security annotations present), {@code serviceName}
 * ({@code spring.application.name}), {@code consumes}/{@code produces},
 * header/cookie params, and request-body fields (name + type + required +
 * validation constraints, nested for DTOs). {@code path} includes
 * {@code server.servlet.context-path} when one is configured, so the path
 * shown in the Explorer is the path clients actually call.</p>
 */
public record ApiEndpointMetadata(
        String path,
        String httpMethod,
        String controllerName,
        String controllerPackage,
        String methodName,
        String description,
        List<String> pathParams,
        List<String> requiredQueryParams,
        List<String> optionalQueryParams,
        String requestBodyType,
        List<RequestBodyField> requestBodyFields,
        String responseType,
        boolean deprecated,
        boolean authRequired,
        String serviceName,
        List<String> consumes,
        List<String> produces,
        List<ParamInfo> headerParams,
        List<ParamInfo> cookieParams,
        List<RequestBodyField> responseFields
) {

    /** One header/cookie parameter. */
    public record ParamInfo(String name, boolean required) {}

    /**
     * One request-body field; {@code fields} holds nested DTO fields,
     * {@code constraints} holds validation annotations in plain text
     * (for example {@code "NotBlank"}, {@code "Size(max=50)"}).
     */
    public record RequestBodyField(String name, String type, List<RequestBodyField> fields,
                                   boolean required, List<String> constraints) {
        public RequestBodyField {
            fields = fields == null ? List.of() : List.copyOf(fields);
            constraints = constraints == null ? List.of() : List.copyOf(constraints);
        }

        public RequestBodyField(String name, String type, List<RequestBodyField> fields) {
            this(name, type, fields, false, List.of());
        }

        public RequestBodyField(String name, String type) {
            this(name, type, List.of(), false, List.of());
        }
    }

    public ApiEndpointMetadata {
        pathParams = copy(pathParams);
        requiredQueryParams = copy(requiredQueryParams);
        optionalQueryParams = copy(optionalQueryParams);
        requestBodyFields = copy(requestBodyFields);
        consumes = copy(consumes);
        produces = copy(produces);
        headerParams = copy(headerParams);
        cookieParams = copy(cookieParams);
        responseFields = copy(responseFields);
    }

    /** Compatibility constructor predating response-field extraction. */
    public ApiEndpointMetadata(String path, String httpMethod, String controllerName,
                               String controllerPackage, String methodName, String description,
                               List<String> pathParams, List<String> requiredQueryParams,
                               List<String> optionalQueryParams, String requestBodyType,
                               List<RequestBodyField> requestBodyFields, String responseType,
                               boolean deprecated, boolean authRequired, String serviceName,
                               List<String> consumes, List<String> produces,
                               List<ParamInfo> headerParams, List<ParamInfo> cookieParams) {
        this(path, httpMethod, controllerName, controllerPackage, methodName, description,
                pathParams, requiredQueryParams, optionalQueryParams, requestBodyType,
                requestBodyFields, responseType, deprecated, authRequired, serviceName,
                consumes, produces, headerParams, cookieParams, List.of());
    }

    /** Copy with a different service name (peer aggregation relabelling). */
    public ApiEndpointMetadata withServiceName(String newServiceName) {
        return new ApiEndpointMetadata(path, httpMethod, controllerName, controllerPackage,
                methodName, description, pathParams, requiredQueryParams,
                optionalQueryParams, requestBodyType, requestBodyFields, responseType,
                deprecated, authRequired, newServiceName, consumes, produces,
                headerParams, cookieParams, responseFields);
    }

    private static <T> List<T> copy(List<T> list) {
        return list == null ? List.of() : List.copyOf(list);
    }

    /** Compatibility constructor predating the additive metadata fields. */
    public ApiEndpointMetadata(String path, String httpMethod, String controllerName,
                               String controllerPackage, String methodName, String description,
                               List<String> pathParams, List<String> requiredQueryParams,
                               List<String> optionalQueryParams, String requestBodyType,
                               List<RequestBodyField> requestBodyFields, String responseType) {
        this(path, httpMethod, controllerName, controllerPackage, methodName, description,
                pathParams, requiredQueryParams, optionalQueryParams, requestBodyType,
                requestBodyFields, responseType,
                false, false, null, List.of(), List.of(), List.of(), List.of());
    }

    /** Compatibility constructor predating package / request-body-field metadata. */
    public ApiEndpointMetadata(String path, String httpMethod, String controllerName,
                               String methodName, String description,
                               List<String> pathParams, List<String> requiredQueryParams,
                               List<String> optionalQueryParams, String requestBodyType,
                               String responseType) {
        this(path, httpMethod, controllerName, null, methodName, description,
                pathParams, requiredQueryParams, optionalQueryParams,
                requestBodyType, List.of(), responseType);
    }

    /**
     * Produces the structured plain-text document for this endpoint; the
     * AI service indexes it and answers chat questions from it.
     */
    public String toDocumentText() {
        return """
                Endpoint         : [%s] %s
                Service          : %s
                Controller       : %s
                Method           : %s
                Path Params      : %s
                Required Params  : %s
                Optional Params  : %s
                Header Params    : %s
                Cookie Params    : %s
                Request Body     : %s
                Request Body Fields : %s
                Response Type    : %s
                Response Fields  : %s
                Consumes         : %s
                Produces         : %s
                Deprecated       : %s
                Auth Required    : %s
                Summary          : %s
                """.formatted(
                httpMethod, path,
                serviceName == null || serviceName.isBlank() ? "local" : serviceName,
                controllerName, methodName,
                joinOrNone(pathParams),
                joinOrNone(requiredQueryParams),
                joinOrNone(optionalQueryParams),
                describeParams(headerParams),
                describeParams(cookieParams),
                requestBodyType != null ? requestBodyType : "none",
                requestBodyFields.isEmpty() ? "none" : describeFields(requestBodyFields, ""),
                responseType != null ? responseType : "void",
                responseFields.isEmpty() ? "none" : describeFields(responseFields, ""),
                joinOrNone(consumes),
                joinOrNone(produces),
                deprecated ? "yes" : "no",
                authRequired ? "yes (security annotation present)" : "no",
                description);
    }

    private static String joinOrNone(List<String> values) {
        return values.isEmpty() ? "none" : String.join(", ", values);
    }

    private static String describeParams(List<ParamInfo> params) {
        if (params.isEmpty()) return "none";
        return String.join(", ", params.stream()
                .map(param -> param.name() + (param.required() ? " (required)" : " (optional)"))
                .toList());
    }

    /** Flattened {@code name (Type, required, NotBlank)} list for the document text. */
    private static String describeFields(List<RequestBodyField> fields, String prefix) {
        StringBuilder out = new StringBuilder();
        for (RequestBodyField field : fields) {
            if (!out.isEmpty()) out.append(", ");
            out.append(prefix).append(field.name()).append(" (").append(field.type());
            if (field.required()) out.append(", required");
            field.constraints().forEach(c -> out.append(", ").append(c));
            out.append(')');
            if (!field.fields().isEmpty()) {
                out.append(", ").append(describeFields(field.fields(), prefix + field.name() + "."));
            }
        }
        return out.toString();
    }
}
