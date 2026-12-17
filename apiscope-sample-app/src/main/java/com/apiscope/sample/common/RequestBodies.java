package com.apiscope.sample.common;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Null-safety for the demo controllers that accept a raw
 * {@code Map<String, Object>} JSON body.
 *
 * <p>An explicit JSON {@code null} body binds to a {@code null} map, and
 * explicit {@code null} field values ({@code {"email": null}}) survive in
 * the map — both used to NPE inside {@code Map.of(...)} responses and
 * surface as 500s. {@link #orEmpty(Map)} normalises both cases to "field
 * absent", so stub endpoints answer with their defaults and validating
 * endpoints reject the missing required field with a 400.</p>
 */
public final class RequestBodies {

    private RequestBodies() {
    }

    /** The body with null-valued entries removed; empty map for a null body. */
    public static Map<String, Object> orEmpty(Map<String, Object> request) {
        if (request == null || request.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> cleaned = new LinkedHashMap<>();
        request.forEach((key, value) -> {
            if (key != null && value != null) {
                cleaned.put(key, value);
            }
        });
        return cleaned;
    }
}
