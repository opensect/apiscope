package com.apiscope.core.testing;

import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.apiscope.core.scanner.ApiEndpointMetadata.RequestBodyField;
import com.apiscope.core.testing.MockDataResponse.Values;

import java.util.List;
import java.util.Map;

/**
 * Completeness check for validated LLM mock data: every known input must
 * carry a value — all path/query params and, recursively, every known
 * body field (nested objects complete, arrays non-empty). Anything less
 * is rejected as invalid rather than silently gap-filled, because there
 * is no fallback generator. Headers are exempt: the UI already provides
 * editable Content-Type / Authorization rows.
 */
final class MockCompleteness {

    private MockCompleteness() {}

    static boolean isComplete(Values values, ApiEndpointMetadata endpoint) {
        if (!values.pathParams().keySet().containsAll(endpoint.pathParams())) return false;
        if (!values.queryParams().keySet().containsAll(endpoint.requiredQueryParams())) {
            return false;
        }
        if (!values.queryParams().keySet().containsAll(endpoint.optionalQueryParams())) {
            return false;
        }
        if (endpoint.requestBodyType() == null) return true;
        if (values.body() == null || values.body().isEmpty()) return false;
        // Body type known but fields not (e.g. Map): any non-empty object counts.
        if (endpoint.requestBodyFields().isEmpty()) return true;
        return fieldsComplete(values.body(), endpoint.requestBodyFields());
    }

    private static boolean fieldsComplete(Map<String, Object> object,
                                          List<RequestBodyField> fields) {
        for (RequestBodyField field : fields) {
            Object value = object.get(field.name());
            if (value == null) return false;
            if (!field.fields().isEmpty()) {
                if (value instanceof List<?> items) {
                    if (items.isEmpty()) return false;
                    for (Object item : items) {
                        if (!(item instanceof Map<?, ?> map)
                                || !fieldsComplete(cast(map), field.fields())) {
                            return false;
                        }
                    }
                } else if (value instanceof Map<?, ?> map) {
                    if (!fieldsComplete(cast(map), field.fields())) return false;
                } else {
                    return false;
                }
            } else if (value instanceof List<?> items && items.isEmpty()) {
                return false;
            } else if (value instanceof String text && text.isBlank()) {
                return false;
            }
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Map<?, ?> map) {
        return (Map<String, Object>) map;
    }
}
