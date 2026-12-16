package com.apiscope.core.testing;

import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.apiscope.core.scanner.ApiEndpointMetadata.RequestBodyField;
import com.apiscope.core.testing.MockDataResponse.Values;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Strict validation of LLM mock-data output. The model is untrusted input:
 * only known param/field names survive, values are type-checked or coerced
 * against the scanned metadata, extras are dropped, sizes are capped, and
 * secret-looking fields are replaced with placeholders regardless of what
 * the model returned. Anything unparseable yields {@link Optional#empty()}
 * so the caller reports the reply as invalid mock data.
 */
@Component
class MockResponseParser {

    private static final int MAX_HEADERS = 10;
    private static final int MAX_DEPTH = 4;
    private static final Set<String> BLOCKED_HEADERS = Set.of(
            "host", "content-length", "connection", "cookie", "set-cookie",
            "transfer-encoding", "x-forwarded-for", "x-forwarded-host",
            "x-forwarded-proto", "x-apiscope-admin-token", "x-flow-trace-id");

    private final ObjectMapper objectMapper = new ObjectMapper();

    Optional<Values> parse(String llmOutput, ApiEndpointMetadata endpoint) {
        JsonNode root = readJsonObject(llmOutput);
        if (root == null) return Optional.empty();
        JsonNode values = root.has("values") && root.get("values").isObject()
                ? root.get("values") : root;

        Map<String, Object> pathParams = knownParams(values.get("pathParams"), endpoint.pathParams());
        List<String> queryNames = new ArrayList<>(endpoint.requiredQueryParams());
        queryNames.addAll(endpoint.optionalQueryParams());
        Map<String, Object> queryParams = knownParams(values.get("queryParams"), queryNames);
        Map<String, Object> headers = safeHeaders(values.get("headers"));
        Map<String, Object> body = body(values.get("body"), endpoint);
        return Optional.of(new Values(pathParams, queryParams, headers, body));
    }

    /** Extracts the JSON object from model output, tolerating code fences/prose around it. */
    private JsonNode readJsonObject(String output) {
        if (output == null || output.isBlank()) return null;
        int start = output.indexOf('{');
        int end = output.lastIndexOf('}');
        if (start < 0 || end <= start) return null;
        try {
            JsonNode node = objectMapper.readTree(output.substring(start, end + 1));
            return node != null && node.isObject() ? node : null;
        } catch (Exception ex) {
            return null;
        }
    }

    /** Only known names, scalar values coerced to capped strings. */
    private Map<String, Object> knownParams(JsonNode node, List<String> knownNames) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (node == null || !node.isObject()) return result;
        for (String name : knownNames) {
            JsonNode value = node.get(name);
            if (SecretFieldPolicy.isSecret(name)) {
                result.put(name, SecretFieldPolicy.placeholder(name));
            } else if (value != null && value.isValueNode() && !value.isNull()) {
                String text = MockValueSanitizer.cap(value.asText());
                if (!text.isBlank()) result.put(name, text);
            }
        }
        return result;
    }

    /** Well-formed, non-blocked headers only; secret values become placeholders. */
    private Map<String, Object> safeHeaders(JsonNode node) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (node == null || !node.isObject()) return result;
        node.fields().forEachRemaining(entry -> {
            String name = entry.getKey();
            JsonNode value = entry.getValue();
            if (result.size() >= MAX_HEADERS || !name.matches("[A-Za-z0-9-]+")
                    || BLOCKED_HEADERS.contains(name.toLowerCase(Locale.ROOT))
                    || !value.isValueNode() || value.isNull()) {
                return;
            }
            result.put(name, SecretFieldPolicy.isSecret(name)
                    ? SecretFieldPolicy.placeholder(name)
                    : MockValueSanitizer.cap(value.asText()));
        });
        return result;
    }

    private Map<String, Object> body(JsonNode node, ApiEndpointMetadata endpoint) {
        if (endpoint.requestBodyType() == null) return null;
        if (node == null || !node.isObject()) return new LinkedHashMap<>();
        if (endpoint.requestBodyFields().isEmpty()) {
            // Body type known, fields not (e.g. Map): accept a sanitized object.
            Object sanitized = MockValueSanitizer.sanitize(node, 1);
            @SuppressWarnings("unchecked")
            Map<String, Object> map = sanitized instanceof Map ? (Map<String, Object>) sanitized
                    : new LinkedHashMap<>();
            return map;
        }
        return knownFields(node, endpoint.requestBodyFields(), 1);
    }

    /** Only known fields, each type-checked/coerced against its declared type. */
    private Map<String, Object> knownFields(JsonNode node, List<RequestBodyField> fields, int depth) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (RequestBodyField field : fields) {
            if (SecretFieldPolicy.isSecret(field.name())) {
                result.put(field.name(), SecretFieldPolicy.placeholder(field.name()));
                continue;
            }
            JsonNode value = node.get(field.name());
            if (value == null || value.isNull()) continue;
            Object coerced = coerce(value, field, depth);
            if (coerced != null) result.put(field.name(), coerced);
        }
        return result;
    }

    private Object coerce(JsonNode value, RequestBodyField field, int depth) {
        String type = field.type() == null ? "" : field.type();
        String lower = type.toLowerCase(Locale.ROOT);
        if (!field.fields().isEmpty() && depth < MAX_DEPTH) {
            if (FieldTypes.isCollection(type)) {
                if (!value.isArray()) return null;
                List<Object> items = new ArrayList<>();
                value.forEach(item -> {
                    if (item.isObject() && items.size() < 10) {
                        items.add(knownFields(item, field.fields(), depth + 1));
                    }
                });
                return items.isEmpty() ? null : items;
            }
            return value.isObject() ? knownFields(value, field.fields(), depth + 1) : null;
        }
        if (FieldTypes.isCollection(type)) {
            if (!value.isArray()) return null;
            String element = FieldTypes.elementType(type);
            List<Object> items = new ArrayList<>();
            value.forEach(item -> {
                Object coerced = coerceScalar(item, field.name(), element);
                if (coerced != null && items.size() < 10) items.add(coerced);
            });
            return items.isEmpty() ? null : items;
        }
        if (lower.startsWith("map") || lower.equals("object")) {
            return value.isObject() ? MockValueSanitizer.sanitize(value, depth) : null;
        }
        return coerceScalar(value, field.name(), type);
    }

    /** Scalar coercion: numbers/booleans must parse, strings are capped. */
    private Object coerceScalar(JsonNode value, String name, String type) {
        if (value == null || !value.isValueNode() || value.isNull()) return null;
        String lower = type == null ? "" : type.toLowerCase(Locale.ROOT);
        try {
            if (lower.contains("bool")) {
                if (value.isBoolean()) return value.booleanValue();
                String text = value.asText().trim().toLowerCase(Locale.ROOT);
                return text.equals("true") || text.equals("false") ? Boolean.valueOf(text) : null;
            }
            if (FieldTypes.isIntegral(lower)) {
                return value.isNumber() ? value.longValue()
                        : Long.parseLong(value.asText().trim());
            }
            if (FieldTypes.isDecimal(lower)) {
                return value.isNumber() ? value.doubleValue()
                        : Double.parseDouble(value.asText().trim());
            }
        } catch (NumberFormatException ex) {
            return null;
        }
        String text = MockValueSanitizer.cap(value.asText());
        return text.isBlank() ? null : text;
    }
}
