package com.apiscope.core.peers;

import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.apiscope.core.scanner.ApiEndpointMetadata.ParamInfo;
import com.apiscope.core.scanner.ApiEndpointMetadata.RequestBodyField;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Rebuilds full {@link ApiEndpointMetadata} (including nested request and
 * response fields) from a peer's {@code GET /apiscope/api/endpoints} JSON.
 *
 * <p>Peers are operator-configured and trusted to describe their own API,
 * but the payload is still parsed defensively: endpoint/field counts,
 * nesting depth and string lengths are capped, malformed entries are
 * skipped instead of failing the whole peer, and control characters are
 * stripped. Vectors are never imported — endpoints are re-embedded
 * locally by the ingestor.</p>
 */
final class PeerEndpointParser {

    static final int MAX_ENDPOINTS = 2000;
    static final int MAX_FIELDS_PER_ENDPOINT = 500;
    static final int MAX_FIELD_DEPTH = 8;
    static final int MAX_LIST_ITEMS = 200;

    private static final int MAX_PATH_LENGTH = 1000;
    private static final int MAX_NAME_LENGTH = 200;
    private static final int MAX_TYPE_LENGTH = 500;
    private static final int MAX_DESCRIPTION_LENGTH = 2000;
    private static final Set<String> METHODS = Set.of(
            "GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS",
            "TRACE", "ANY");

    private final ObjectMapper mapper = new ObjectMapper();

    List<ApiEndpointMetadata> parse(byte[] body, PeerConfig peer)
            throws PeerFetchException {
        JsonNode root;
        try {
            root = mapper.readTree(body);
        } catch (IOException ex) {
            throw new PeerFetchException("The peer returned data that is not valid JSON.");
        }
        JsonNode array = root != null && root.isArray() ? root
                : root != null && root.path("endpoints").isArray()
                        ? root.path("endpoints") : null;
        if (array == null) {
            throw new PeerFetchException("The peer did not return an endpoint list.");
        }
        List<ApiEndpointMetadata> endpoints = new ArrayList<>();
        for (JsonNode node : array) {
            if (endpoints.size() >= MAX_ENDPOINTS) break;
            ApiEndpointMetadata endpoint = parseEndpoint(node, peer);
            if (endpoint != null) endpoints.add(endpoint);
        }
        return List.copyOf(endpoints);
    }

    private ApiEndpointMetadata parseEndpoint(JsonNode node, PeerConfig peer) {
        if (node == null || !node.isObject()) return null;
        // Identity fields are never truncated: an oversized path or
        // method would silently point at the wrong endpoint, so the
        // entry is skipped instead.
        if (node.path("path").isTextual()
                && node.path("path").asText().length() > MAX_PATH_LENGTH) return null;
        if (node.path("httpMethod").isTextual()
                && node.path("httpMethod").asText().length() > 10) return null;
        String path = text(node, "path", MAX_PATH_LENGTH);
        String method = text(node, "httpMethod", 10);
        if (path == null || method == null) return null;
        method = method.trim().toUpperCase(Locale.ROOT);
        if (!METHODS.contains(method) || !isValidPath(path)) return null;
        AtomicInteger fieldBudget = new AtomicInteger(MAX_FIELDS_PER_ENDPOINT);
        // Service identity is never taken from the payload: a peer could
        // otherwise impersonate this service (or another peer) and have
        // its endpoints merged into / deduplicated against theirs. The
        // operator-configured label (or peer-N) is the identity.
        return new ApiEndpointMetadata(
                path,
                method,
                orDefault(text(node, "controllerName", MAX_NAME_LENGTH), "UnknownController"),
                text(node, "controllerPackage", MAX_NAME_LENGTH),
                orDefault(text(node, "methodName", MAX_NAME_LENGTH), "unknown"),
                orDefault(text(node, "description", MAX_DESCRIPTION_LENGTH), ""),
                stringList(node, "pathParams"),
                stringList(node, "requiredQueryParams"),
                stringList(node, "optionalQueryParams"),
                text(node, "requestBodyType", MAX_TYPE_LENGTH),
                fields(node.path("requestBodyFields"), 0, fieldBudget),
                text(node, "responseType", MAX_TYPE_LENGTH),
                node.path("deprecated").asBoolean(false),
                node.path("authRequired").asBoolean(false),
                peer.fallbackServiceName(),
                stringList(node, "consumes"),
                stringList(node, "produces"),
                params(node.path("headerParams")),
                params(node.path("cookieParams")),
                fields(node.path("responseFields"), 0, fieldBudget));
    }

    private boolean isValidPath(String path) {
        return (path.isEmpty() || path.startsWith("/"))
                && path.chars().noneMatch(Character::isWhitespace)
                && path.chars().noneMatch(Character::isISOControl);
    }

    private List<RequestBodyField> fields(JsonNode array, int depth,
                                          AtomicInteger budget) {
        if (array == null || !array.isArray() || depth > MAX_FIELD_DEPTH) {
            return List.of();
        }
        List<RequestBodyField> fields = new ArrayList<>();
        for (JsonNode node : array) {
            if (fields.size() >= MAX_LIST_ITEMS || budget.get() <= 0) break;
            if (!node.isObject()) continue;
            String name = text(node, "name", MAX_NAME_LENGTH);
            if (name == null || name.isBlank()) continue;
            budget.decrementAndGet();
            fields.add(new RequestBodyField(
                    name.trim(),
                    orDefault(text(node, "type", MAX_TYPE_LENGTH), "Object"),
                    fields(node.path("fields"), depth + 1, budget),
                    node.path("required").asBoolean(false),
                    stringList(node, "constraints")));
        }
        return List.copyOf(fields);
    }

    private List<ParamInfo> params(JsonNode array) {
        if (array == null || !array.isArray()) return List.of();
        List<ParamInfo> params = new ArrayList<>();
        for (JsonNode node : array) {
            if (params.size() >= MAX_LIST_ITEMS) break;
            if (!node.isObject()) continue;
            String name = text(node, "name", MAX_NAME_LENGTH);
            if (name == null || name.isBlank()) continue;
            params.add(new ParamInfo(name.trim(),
                    node.path("required").asBoolean(false)));
        }
        return List.copyOf(params);
    }

    private List<String> stringList(JsonNode node, String field) {
        JsonNode array = node.path(field);
        if (!array.isArray()) return List.of();
        List<String> values = new ArrayList<>();
        for (JsonNode item : array) {
            if (values.size() >= MAX_LIST_ITEMS) break;
            if (!item.isTextual()) continue;
            String value = clean(item.asText(), MAX_NAME_LENGTH);
            if (value != null && !value.isBlank()) values.add(value.trim());
        }
        return List.copyOf(values);
    }

    /** Text field value cleaned and capped; null when absent or not text. */
    private String text(JsonNode node, String field, int maxLength) {
        JsonNode value = node.path(field);
        return value.isTextual() ? clean(value.asText(), maxLength) : null;
    }

    private String clean(String value, int maxLength) {
        if (value == null) return null;
        StringBuilder cleaned = new StringBuilder(value.length());
        value.chars().forEach(ch -> cleaned.append(
                Character.isISOControl(ch) ? ' ' : (char) ch));
        String result = cleaned.toString();
        return result.length() > maxLength
                ? result.substring(0, maxLength) : result;
    }

    private String orDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
