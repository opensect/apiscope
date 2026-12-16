package com.apiscope.core.testing;

import java.util.Locale;

/**
 * Declared-type classification for strict validation of LLM mock data
 * (collection / integral / decimal / element type). Validation only —
 * this never invents values.
 */
final class FieldTypes {

    private FieldTypes() {}

    static boolean isCollection(String type) {
        if (type == null) return false;
        String t = type.toLowerCase(Locale.ROOT);
        return t.endsWith("[]") || t.startsWith("list") || t.startsWith("set")
                || t.startsWith("collection") || t.startsWith("iterable");
    }

    static boolean isIntegral(String lowerType) {
        return lowerType.matches(".*\\b(int|integer|long|short|byte|biginteger)\\b.*");
    }

    static boolean isDecimal(String lowerType) {
        return lowerType.matches(".*\\b(double|float|bigdecimal|number)\\b.*");
    }

    /** {@code List<Item>} → {@code Item}; {@code String[]} → {@code String}. */
    static String elementType(String type) {
        if (type == null) return "String";
        if (type.endsWith("[]")) return type.substring(0, type.length() - 2);
        int open = type.indexOf('<');
        int close = type.lastIndexOf('>');
        if (open >= 0 && close > open) return type.substring(open + 1, close).trim();
        return "String";
    }
}
