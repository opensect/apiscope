package com.apiscope.core.testing;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Sanitizes free-form LLM JSON (bodies whose field structure is unknown,
 * e.g. {@code Map<String, Object>} endpoints): capped keys, depth, list
 * size and string length, with secret-looking values replaced by
 * placeholders. Split from {@link MockResponseParser} (SRP).
 */
final class MockValueSanitizer {

    static final int MAX_TEXT_LENGTH = 500;
    private static final int MAX_KEYS = 50;
    private static final int MAX_ITEMS = 10;
    private static final int MAX_DEPTH = 4;

    private MockValueSanitizer() {}

    static Object sanitize(JsonNode node, int depth) {
        if (node.isObject()) {
            if (depth > MAX_DEPTH) return Map.of();
            Map<String, Object> result = new LinkedHashMap<>();
            node.fields().forEachRemaining(entry -> {
                if (result.size() >= MAX_KEYS) return;
                // Only string values are replaced: tokenCount: 5 is a
                // number about a token, not a credential.
                boolean secretString = SecretFieldPolicy.isSecret(entry.getKey())
                        && entry.getValue().isTextual();
                result.put(entry.getKey(), secretString
                        ? SecretFieldPolicy.placeholder(entry.getKey())
                        : sanitize(entry.getValue(), depth + 1));
            });
            return result;
        }
        if (node.isArray()) {
            List<Object> items = new ArrayList<>();
            node.forEach(item -> {
                if (items.size() < MAX_ITEMS) items.add(sanitize(item, depth + 1));
            });
            return items;
        }
        if (node.isNumber()) {
            Number number = node.numberValue();
            if (number instanceof Double d && !Double.isFinite(d)) return null;
            if (number instanceof Float f && !Float.isFinite(f)) return null;
            return number;
        }
        if (node.isBoolean()) return node.booleanValue();
        if (node.isNull()) return null;
        return cap(node.asText());
    }

    static String cap(String text) {
        if (text == null) return "";
        String trimmed = text.trim();
        return trimmed.length() <= MAX_TEXT_LENGTH
                ? trimmed : trimmed.substring(0, MAX_TEXT_LENGTH);
    }
}
