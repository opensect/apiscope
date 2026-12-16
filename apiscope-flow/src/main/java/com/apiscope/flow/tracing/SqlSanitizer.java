package com.apiscope.flow.tracing;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sanitizes SQL for span attributes: string/number literals become
 * {@code ?}, comments are stripped, whitespace collapsed, length capped.
 * Span attributes must never carry SQL literal values (they can contain
 * personal data or secrets).
 */
final class SqlSanitizer {

    private static final int MAX_LENGTH = 500;
    private static final Pattern STRING_LITERAL = Pattern.compile("'(?:[^']|'')*'");
    private static final Pattern NUMBER_LITERAL =
            Pattern.compile("(?<![\\w.])-?\\d+(?:\\.\\d+)?(?![\\w.])");
    private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);
    private static final Pattern LINE_COMMENT = Pattern.compile("--[^\\n]*");
    private static final Pattern TABLE = Pattern.compile(
            "\\b(?:from|into|update|join)\\s+([A-Za-z0-9_.]+)", Pattern.CASE_INSENSITIVE);

    private SqlSanitizer() {}

    static String sanitize(String sql) {
        if (sql == null) return "";
        String result = BLOCK_COMMENT.matcher(sql).replaceAll(" ");
        result = LINE_COMMENT.matcher(result).replaceAll(" ");
        result = STRING_LITERAL.matcher(result).replaceAll("?");
        result = NUMBER_LITERAL.matcher(result).replaceAll("?");
        result = result.replaceAll("\\s+", " ").trim();
        return result.length() <= MAX_LENGTH ? result : result.substring(0, MAX_LENGTH);
    }

    /** Operation name like {@code SELECT users} or {@code INSERT orders}. */
    static String operationName(String sql) {
        if (sql == null || sql.isBlank()) return "db query";
        String verb = sql.trim().split("\\s+")[0].toUpperCase(Locale.ROOT);
        Matcher matcher = TABLE.matcher(sql);
        return matcher.find() ? verb + " " + matcher.group(1) : verb;
    }
}
