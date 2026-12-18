package com.apiscope.core.peers;

import java.util.Locale;

/**
 * Service identity normalisation shared by aggregation, document IDs,
 * document sync and mock-data lookup. A blank service name means this
 * application's own endpoints and is displayed as {@code "local"};
 * identity comparisons are case-insensitive and ignore surrounding space,
 * so {@code " Billing "} and {@code "billing"} are the same service.
 */
public final class ServiceNames {

    public static final String LOCAL = "local";

    private ServiceNames() {}

    /** Display form: trimmed original, or {@code "local"} when blank. */
    public static String display(String serviceName) {
        return serviceName == null || serviceName.isBlank()
                ? LOCAL : serviceName.trim();
    }

    /** Identity form used in keys, signatures and document IDs. */
    public static String normalized(String serviceName) {
        return display(serviceName).toLowerCase(Locale.ROOT);
    }

    /** Whether two service names identify the same service. */
    public static boolean same(String first, String second) {
        return normalized(first).equals(normalized(second));
    }
}
