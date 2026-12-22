package com.apiscope.core.aiservice;

import com.apiscope.core.peers.ServiceNames;
import com.apiscope.core.scanner.ApiEndpointMetadata;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Converts scanned endpoints to the documents sent to the AI service:
 * structured plain text (see
 * {@link ApiEndpointMetadata#toDocumentText()}), deterministic IDs
 * (stable across restarts, so re-syncing replaces instead of
 * duplicating) and a fingerprint of the exact document set (so an
 * unchanged set is not re-sent). This is plain data shaping, not AI:
 * embedding and indexing happen in the Python service.
 */
public final class EndpointDocuments {

    /** One document in the {@code POST /internal/v1/documents/sync} body. */
    public record Document(String id, String text, Map<String, Object> metadata) {
        public Document {
            metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
        }
    }

    private EndpointDocuments() {}

    /**
     * Documents with near-duplicates collapsed: endpoints with the same
     * service, method+path and input signature (params, body type/fields)
     * produce one canonical document. The same method+path from two
     * different services is never collapsed, and the Explorer always
     * shows every scanned endpoint regardless.
     */
    public static List<Document> toDocuments(List<ApiEndpointMetadata> endpoints) {
        Map<String, Document> bySignature = new LinkedHashMap<>();
        for (ApiEndpointMetadata endpoint : endpoints) {
            bySignature.putIfAbsent(signature(endpoint), toDocument(endpoint));
        }
        return List.copyOf(bySignature.values());
    }

    private static String signature(ApiEndpointMetadata endpoint) {
        return ServiceNames.normalized(endpoint.serviceName())
                + " " + endpoint.httpMethod() + " " + endpoint.path()
                + " " + endpoint.pathParams()
                + " " + endpoint.requiredQueryParams()
                + " " + endpoint.optionalQueryParams()
                + " " + endpoint.requestBodyType()
                + " " + endpoint.requestBodyFields();
    }

    public static Document toDocument(ApiEndpointMetadata endpoint) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (endpoint.path() != null) metadata.put("path", endpoint.path());
        if (endpoint.httpMethod() != null) metadata.put("httpMethod", endpoint.httpMethod());
        if (endpoint.controllerName() != null) metadata.put("controller", endpoint.controllerName());
        if (endpoint.controllerPackage() != null) metadata.put("package", endpoint.controllerPackage());
        if (endpoint.methodName() != null) metadata.put("method", endpoint.methodName());
        metadata.put("serviceName", ServiceNames.display(endpoint.serviceName()));
        return new Document(documentId(endpoint), endpoint.toDocumentText(), metadata);
    }

    /**
     * Deterministic ID from the endpoint identity, including the
     * normalised service (blank means {@code "local"}), so the same
     * method+path in two services gets two documents.
     */
    public static String documentId(ApiEndpointMetadata endpoint) {
        // Include the input signature: overloaded handlers with the
        // same service/method/path/controller#method but different
        // parameters or body are different documents and must not
        // overwrite each other in the index.
        String identity = ServiceNames.normalized(endpoint.serviceName())
                + " " + endpoint.httpMethod() + " " + endpoint.path()
                + " " + endpoint.controllerName() + "#" + endpoint.methodName()
                + " " + signature(endpoint);
        return UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)).toString();
    }

    /** Fingerprint of the exact document set (IDs + text). */
    public static String fingerprint(List<Document> documents) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            documents.stream()
                    .sorted(Comparator.comparing(Document::id))
                    .forEach(doc -> {
                        digest.update(doc.id().getBytes(StandardCharsets.UTF_8));
                        digest.update((byte) '\n');
                        digest.update(doc.text().getBytes(StandardCharsets.UTF_8));
                        digest.update((byte) '\n');
                    });
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            // SHA-256 is guaranteed to exist on every JVM.
            throw new IllegalStateException("SHA-256 not available", ex);
        }
    }
}
