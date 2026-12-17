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
            "x-forwarded-proto", "x-apiscope-admin-token",
            "x-apiscope-peer-token", "x-flow-trace-id", "forwarded",
            "x-real-ip", "x-original-url", "x-rewrite-url", "x-host",
            "x-forwarded-server", "x-forwarded-port");
    /** Headers always allowed in generated mock data, declared or not. */
    private static final Set<String> ALWAYS_ALLOWED_HEADERS = Set.of(
            "content-type", "authorization");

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
        Map<String, Object> headers = safeHeaders(values.get("headers"), endpoint);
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

    /**
     * Allowlisted headers only: the endpoint's declared header parameters
     * plus Content-Type/Authorization. Anything else the model invents —
     * forwarding/proxy headers, APIScope's own token headers, arbitrary
     * extras — is dropped, because generated headers are later sent with a
     * real request by the testing UI. Blocked names stay blocked even if
     * declared. Secret values become placeholders.
     */
    private Map<String, Object> safeHeaders(JsonNode node,
                                            ApiEndpointMetadata endpoint) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (node == null || !node.isObject()) return result;
        Map<String, String> allowed = new LinkedHashMap<>();
        endpoint.headerParams().forEach(param ->
                allowed.put(param.name().toLowerCase(Locale.ROOT), param.name()));
        ALWAYS_ALLOWED_HEADERS.forEach(name -> allowed.putIfAbsent(name,
                "content-type".equals(name) ? "Content-Type" : "Authorization"));
        node.fields().forEachRemaining(entry -> {
            String name = entry.getKey();
            JsonNode value = entry.getValue();
            String lower = name.toLowerCase(Locale.ROOT);
            String canonical = allowed.get(lower);
            if (result.size() >= MAX_HEADERS || canonical == null
                    || !name.matches("[A-Za-z0-9-]+")
                    || BLOCKED_HEADERS.contains(lower)
                    || !value.isValueNode() || value.isNull()) {
                return;
            }
            result.put(canonical, SecretFieldPolicy.isSecret(canonical)
                    ? SecretFieldPolicy.placeholder(canonical)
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
            if (SecretFieldPolicy.isSecret(field.name(), field.type())) {
                result.put(field.name(), SecretFieldPolicy.placeholder(field.name()));
                continue;
            }
            JsonNode value = node.get(field.name());
            if (value == null || value.isNull()) continue;
            Object coerced = coerce(value, field, depth);
            if (coerced != null && satisfiesConstraints(coerced, field)) {
                result.put(field.name(), coerced);
            }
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

    /**
     * Cheap declared-constraint validation (Min/Max/DecimalMin/DecimalMax
     * on numbers, Size/Length on strings and collections). A violating
     * value is dropped, which makes the reply incomplete and therefore
     * invalid mock data instead of silently sending a bad request.
     * Pattern constraints are not evaluated (untrusted regex cost).
     */
    private boolean satisfiesConstraints(Object value, RequestBodyField field) {
        for (String constraint : field.constraints()) {
            try {
                if (value instanceof Number number) {
                    double numeric = number.doubleValue();
                    if (constraint.startsWith("Min(")
                            && numeric < constraintValue(constraint)) return false;
                    if (constraint.startsWith("Max(")
                            && numeric > constraintValue(constraint)) return false;
                    if (constraint.startsWith("DecimalMin(")
                            && numeric < constraintValue(constraint)) return false;
                    if (constraint.startsWith("DecimalMax(")
                            && numeric > constraintValue(constraint)) return false;
                }
                int size = value instanceof String text ? text.length()
                        : value instanceof java.util.Collection<?> items
                                ? items.size() : -1;
                if (size >= 0 && (constraint.startsWith("Size(")
                        || constraint.startsWith("Length("))) {
                    if (size < constraintBound(constraint, "min=")) return false;
                    if (size > constraintBound(constraint, "max=")) return false;
                }
            } catch (RuntimeException ex) {
                // Unparseable constraint text: ignore that constraint.
            }
        }
        return true;
    }

    private double constraintValue(String constraint) {
        int start = constraint.indexOf("value=");
        int end = constraint.indexOf(')', start);
        return Double.parseDouble(constraint.substring(start + 6, end).trim());
    }

    private int constraintBound(String constraint, String key) {
        int start = constraint.indexOf(key);
        if (start < 0) return key.equals("min=") ? 0 : Integer.MAX_VALUE;
        int end = start + key.length();
        while (end < constraint.length()
                && (Character.isDigit(constraint.charAt(end))
                        || constraint.charAt(end) == '-')) {
            end++;
        }
        return Integer.parseInt(constraint.substring(start + key.length(), end));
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
                if (value.isNumber()) {
                    // Strict: 1.9 must not silently truncate to 1, and a
                    // huge integer must not wrap. 1.0 is a whole number.
                    try {
                        return value.decimalValue().longValueExact();
                    } catch (ArithmeticException ex) {
                        return null;
                    }
                }
                return Long.parseLong(value.asText().trim());
            }
            if (FieldTypes.isDecimal(lower)) {
                double parsed = value.isNumber() ? value.doubleValue()
                        : Double.parseDouble(value.asText().trim());
                // NaN/Infinity are not usable mock values (and not JSON).
                return Double.isFinite(parsed) ? parsed : null;
            }
        } catch (NumberFormatException ex) {
            return null;
        }
        String text = MockValueSanitizer.cap(value.asText());
        return text.isBlank() ? null : text;
    }
}
