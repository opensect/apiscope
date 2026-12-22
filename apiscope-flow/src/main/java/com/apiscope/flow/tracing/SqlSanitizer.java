package com.apiscope.flow.tracing;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sanitizes SQL for display in spans and flow steps: string/number
 * literals become {@code ?}, comments are stripped, whitespace
 * collapsed, length capped. Sanitized SQL must never carry literal
 * values (they can contain personal data or secrets).
 *
 * <p>Single-pass tokenizer that tracks string state, so a literal
 * containing a comment marker ({@code 'a -- b'}, {@code 'x /* y'}) is
 * consumed as one literal instead of leaking its tail, and comment
 * text containing quotes cannot start a phantom string. Handles
 * doubled-quote and backslash escapes, prefixed literals
 * ({@code E'…'}, {@code X'…'}, {@code B'…'}, {@code N'…'}),
 * PostgreSQL dollar-quoted strings ({@code $$…$$}, {@code $tag$…$tag$}),
 * hex numbers ({@code 0x…}), quoted identifiers ({@code "…"},
 * {@code `…`}, {@code […]}, kept verbatim), line/block comments
 * (block comments nest, as in PostgreSQL), and unterminated
 * literals/comments (consumed to the end — fail closed).</p>
 */
public final class SqlSanitizer {

    private static final int MAX_LENGTH = 500;
    private static final Pattern TABLE = Pattern.compile(
            "\\b(?:from|into|update|join)\\s+([A-Za-z0-9_.\"`]+)",
            Pattern.CASE_INSENSITIVE);

    private SqlSanitizer() {}

    public static String sanitize(String sql) {
        if (sql == null) return "";
        StringBuilder out = new StringBuilder(Math.min(sql.length(), MAX_LENGTH + 16));
        int i = 0;
        int n = sql.length();
        while (i < n) {
            char c = sql.charAt(i);
            // Comments (only recognised outside literals — we are outside).
            if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-') {
                i = skipLineComment(sql, i);
                out.append(' ');
                continue;
            }
            if (c == '#') {
                i = skipLineComment(sql, i);
                out.append(' ');
                continue;
            }
            if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                i = skipBlockComment(sql, i);
                out.append(' ');
                continue;
            }
            // Prefixed literal: E'…' X'…' B'…' N'…' (prefix not part of a word).
            if ((c == 'e' || c == 'E' || c == 'x' || c == 'X'
                    || c == 'b' || c == 'B' || c == 'n' || c == 'N')
                    && i + 1 < n && sql.charAt(i + 1) == '\''
                    && (i == 0 || !isWordChar(sql.charAt(i - 1)))) {
                // Only E'…' defines backslash escapes; other prefixes
                // follow the plain-literal ambiguity rule below.
                int end = skipQuoted(sql, i + 1, '\'', c == 'e' || c == 'E');
                out.append('?');
                if (end < 0) break; // ambiguous escape: fail closed
                i = end;
                continue;
            }
            if (c == '\'') {
                int end = skipQuoted(sql, i, '\'', false);
                out.append('?');
                if (end < 0) break;
                i = end;
                continue;
            }
            // Dollar-quoted string $tag$…$tag$ (not a $1 placeholder).
            if (c == '$') {
                int end = dollarQuoteEnd(sql, i);
                if (end > i) {
                    i = end;
                    out.append('?');
                    continue;
                }
            }
            // Quoted identifiers are consumed as one token so comment
            // markers inside them are never treated as comments, but
            // their contents are kept only when plainly identifier-like:
            // in several dialects "…" is a string literal, and a quoted
            // name can itself carry personal data (M11).
            if (c == '"' || c == '`') {
                int end = skipQuoted(sql, i, c, false);
                if (end < 0) {
                    out.append(c).append('?').append(c);
                    break;
                }
                String content = sql.substring(i + 1,
                        Math.max(i + 1, end - 1));
                if (isSafeIdentifier(content)) {
                    out.append(sql, i, end);
                } else {
                    out.append(c).append('?').append(c);
                }
                i = end;
                continue;
            }
            if (c == '[') {
                int end = skipBracketIdentifier(sql, i);
                String content = sql.substring(i + 1,
                        Math.max(i + 1, Math.min(end - 1, n)));
                if (end <= n && isSafeIdentifier(content)) {
                    out.append(sql, i, end);
                } else {
                    out.append("[?]");
                }
                i = end;
                continue;
            }
            // Signed number literal after an operator/opening token.
            if ((c == '-' || c == '+') && i + 1 < n && isDigit(sql.charAt(i + 1))
                    && (i == 0 || "=(,<>!+-*/%".indexOf(sql.charAt(i - 1)) >= 0
                            || Character.isWhitespace(sql.charAt(i - 1)))) {
                i = skipNumber(sql, i + 1);
                out.append('?');
                continue;
            }
            // Number literal (incl. hex 0x…, exponent, leading-dot).
            if (isDigit(c) || (c == '.' && i + 1 < n && isDigit(sql.charAt(i + 1)))) {
                if (i > 0 && (isWordChar(sql.charAt(i - 1))
                        || sql.charAt(i - 1) == '.')) {
                    out.append(c); // part of an identifier, e.g. t2.col1
                    i++;
                    continue;
                }
                i = skipNumber(sql, i);
                out.append('?');
                continue;
            }
            out.append(c);
            i++;
        }
        String result = out.toString().replaceAll("\\s+", " ").trim();
        return result.length() <= MAX_LENGTH
                ? result : result.substring(0, MAX_LENGTH);
    }

    /** Operation name like {@code SELECT users} or {@code INSERT orders}. */
    public static String operationName(String sql) {
        if (sql == null || sql.isBlank()) return "db query";
        String sanitized = sanitize(sql);
        if (sanitized.isBlank()) return "db query";
        String verb = sanitized.split("\\s+")[0].toUpperCase(Locale.ROOT);
        Matcher matcher = TABLE.matcher(sanitized);
        return matcher.find() ? verb + " " + matcher.group(1) : verb;
    }

    // ── Token skippers; each returns the index just past the token ─────

    private static int skipLineComment(String sql, int start) {
        int newline = sql.indexOf('\n', start);
        return newline < 0 ? sql.length() : newline + 1;
    }

    private static int skipBlockComment(String sql, int start) {
        int depth = 1;
        int i = start + 2;
        while (i < sql.length() && depth > 0) {
            if (sql.charAt(i) == '/' && i + 1 < sql.length()
                    && sql.charAt(i + 1) == '*') {
                depth++;
                i += 2;
            } else if (sql.charAt(i) == '*' && i + 1 < sql.length()
                    && sql.charAt(i + 1) == '/') {
                depth--;
                i += 2;
            } else {
                i++;
            }
        }
        return i; // unterminated: consumed to end
    }

    /**
     * Skip a quoted token starting at {@code start} (the quote char).
     * Doubled quotes stay inside; an unterminated token consumes the
     * rest (fail closed, nothing leaks).
     *
     * <p>Backslash-quote is dialect-ambiguous outside {@code E'…'}:
     * MySQL treats {@code \'} as an escaped quote, standard SQL ends
     * the literal there. Either reading flips the quote parity of
     * everything after it, so guessing can leak a later literal. When
     * {@code backslashEscapes} is false an odd run of backslashes
     * before a quote therefore returns -1 and the caller truncates
     * the sanitized output at that point (M11).</p>
     */
    private static int skipQuoted(String sql, int start, char quote,
                                  boolean backslashEscapes) {
        int i = start + 1;
        while (i < sql.length()) {
            char c = sql.charAt(i);
            if (c == '\\') {
                int run = 0;
                while (i + run < sql.length() && sql.charAt(i + run) == '\\') {
                    run++;
                }
                boolean quoteAfter = i + run < sql.length()
                        && sql.charAt(i + run) == quote;
                if (quoteAfter && run % 2 == 1 && !backslashEscapes) {
                    return -1; // ambiguous: fail closed
                }
                // Odd run + quote in an E'…' literal: the quote is
                // escaped and stays inside. Even run: the quote closes.
                i += backslashEscapes && quoteAfter && run % 2 == 1
                        ? run + 1 : run;
                continue;
            }
            if (c == quote) {
                if (i + 1 < sql.length() && sql.charAt(i + 1) == quote) {
                    i += 2; // doubled-quote escape
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        return sql.length();
    }

    /** Bracket-quoted identifier, honouring the {@code ]]} escape. */
    private static int skipBracketIdentifier(String sql, int start) {
        int i = start + 1;
        while (i < sql.length()) {
            if (sql.charAt(i) == ']') {
                if (i + 1 < sql.length() && sql.charAt(i + 1) == ']') {
                    i += 2;
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        return sql.length();
    }

    /** Identifier-like content that is safe to keep verbatim. */
    private static boolean isSafeIdentifier(String content) {
        if (content == null || content.isEmpty() || content.length() > 128) {
            return false;
        }
        for (int i = 0; i < content.length(); i++) {
            char c = content.charAt(i);
            if (!isWordChar(c) && c != '.') return false;
        }
        return true;
    }

    /**
     * If a dollar-quoted string starts at {@code start}, return the
     * index just past its closing tag; otherwise return {@code start}.
     * Unterminated dollar quotes consume the rest.
     */
    private static int dollarQuoteEnd(String sql, int start) {
        int i = start + 1;
        // Tag: unquoted identifier chars, must not start with a digit.
        if (i < sql.length() && isDigit(sql.charAt(i))) return start;
        while (i < sql.length()) {
            char c = sql.charAt(i);
            if (c == '$') break;
            if (!isWordChar(c)) return start;
            i++;
        }
        if (i >= sql.length()) return start; // no closing $ of the opener
        String tag = sql.substring(start, i + 1); // includes both $
        int close = sql.indexOf(tag, i + 1);
        return close < 0 ? sql.length() : close + tag.length();
    }

    private static int skipNumber(String sql, int start) {
        int i = start;
        int n = sql.length();
        if (sql.charAt(i) == '0' && i + 1 < n
                && (sql.charAt(i + 1) == 'x' || sql.charAt(i + 1) == 'X')) {
            i += 2;
            while (i < n && (isHexDigit(sql.charAt(i)) || sql.charAt(i) == '_')) i++;
            return i;
        }
        // Binary / octal literals: 0b1010, 0o777 (M11).
        if (sql.charAt(i) == '0' && i + 1 < n
                && (sql.charAt(i + 1) == 'b' || sql.charAt(i + 1) == 'B')) {
            i += 2;
            while (i < n && (sql.charAt(i) == '0' || sql.charAt(i) == '1'
                    || sql.charAt(i) == '_')) i++;
            return i;
        }
        if (sql.charAt(i) == '0' && i + 1 < n
                && (sql.charAt(i + 1) == 'o' || sql.charAt(i + 1) == 'O')) {
            i += 2;
            while (i < n && ((sql.charAt(i) >= '0' && sql.charAt(i) <= '7')
                    || sql.charAt(i) == '_')) i++;
            return i;
        }
        while (i < n && (isDigit(sql.charAt(i)) || sql.charAt(i) == '_')) i++;
        if (i < n && sql.charAt(i) == '.'
                && i + 1 < n && isDigit(sql.charAt(i + 1))) {
            i++;
            while (i < n && isDigit(sql.charAt(i))) i++;
        }
        if (i < n && (sql.charAt(i) == 'e' || sql.charAt(i) == 'E')) {
            int j = i + 1;
            if (j < n && (sql.charAt(j) == '+' || sql.charAt(j) == '-')) j++;
            if (j < n && isDigit(sql.charAt(j))) {
                i = j;
                while (i < n && isDigit(sql.charAt(i))) i++;
            }
        }
        return i;
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isHexDigit(char c) {
        return isDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static boolean isWordChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                || isDigit(c) || c == '_' || c == '$';
    }
}
