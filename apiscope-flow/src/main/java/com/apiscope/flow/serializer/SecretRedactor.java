package com.apiscope.flow.serializer;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Secret-looking field-name policy for flow step payloads, mirroring
 * the core module's mock-data secret policy (flow has no core
 * dependency, so the small logic is duplicated). Matching is by name
 * <em>tokens</em> (camelCase / snake_case split), not substrings, and
 * a measure suffix makes a name non-secret: {@code tokenCount} and
 * {@code passwordLength} are numbers about a secret, not the secret.
 * Plurals ({@code passwords}, {@code tokens}, {@code apiKeys}) match
 * their singular token.
 *
 * <p>Also redacts secret-looking {@code name=value} / {@code name: value}
 * pairs, bearer tokens, JWT-shaped strings and high-entropy token-like
 * strings from free text (exception messages) and serialized JSON,
 * regardless of the field name they sit under.</p>
 */
final class SecretRedactor {

    static final String REDACTED = "***";

    private static final Set<String> SECRET_TOKENS = Set.of(
            "password", "passwd", "pwd", "token", "secret",
            "authorization", "credential", "credentials", "apikey",
            "cookie", "session", "jwt", "otp", "cvv", "cvc", "ssn",
            "auth", "authentication", "bearer", "pin");
    private static final Set<String> KEY_PREFIXES = Set.of(
            "api", "access", "private", "auth", "secret", "session");
    private static final Set<String> MEASURE_TOKENS = Set.of(
            "count", "length", "size", "total", "number", "amount",
            "type", "kind", "format", "expiry", "expires", "ttl", "age",
            "required", "enabled", "present", "exists");

    private static final Pattern BEARER = Pattern.compile(
            "(?i)\\bBearer\\s+[A-Za-z0-9._~+/=-]+");
    private static final Pattern NAME_VALUE = Pattern.compile(
            "(?i)\\b(passwords?|passwd|pwd|tokens?|secrets?|api[-_ ]?keys?"
                    + "|authorization|credentials?|cookies?|sessions?"
                    + "|jwt|otp|cvv|cvc|ssn|auth|bearer|pin)\\b"
                    + "[\"']?(\\s*[:=]\\s*)"
                    + "(\"[^\"]*\"|'[^']*'|\\S+)");
    /** JWT: three base64url segments, header segment starts with eyJ. */
    private static final Pattern JWT = Pattern.compile(
            "\\beyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\b");
    /** Known credential prefixes (cloud / VCS / payment style keys). */
    private static final Pattern KNOWN_KEY = Pattern.compile(
            "\\b(?:sk-[A-Za-z0-9_-]{16,}|gh[pousr]_[A-Za-z0-9]{20,}"
                    + "|AKIA[A-Z0-9]{16}|xox[baprs]-[A-Za-z0-9-]{10,})\\b");
    /** Candidate high-entropy token; judged by {@link #looksHighEntropy}. */
    private static final Pattern TOKEN_CANDIDATE = Pattern.compile(
            "[A-Za-z0-9][A-Za-z0-9_+\\-]{23,}={0,2}");

    private SecretRedactor() {}

    static boolean isSecretName(String name) {
        List<String> tokens = tokens(name);
        for (int i = 0; i < tokens.size(); i++) {
            String token = singular(tokens.get(i));
            boolean secretToken = SECRET_TOKENS.contains(token)
                    || ("key".equals(token) && i > 0
                            && KEY_PREFIXES.contains(singular(tokens.get(i - 1))));
            if (!secretToken) continue;
            for (int j = i + 1; j < tokens.size(); j++) {
                if (MEASURE_TOKENS.contains(tokens.get(j))) return false;
            }
            return true;
        }
        return false;
    }

    /** passwords→password, tokens→token, cookies→cookie, apikeys→apikey. */
    private static String singular(String token) {
        if (token.length() > 3 && token.endsWith("s")
                && !token.endsWith("ss")) {
            return token.substring(0, token.length() - 1);
        }
        return token;
    }

    /**
     * Redact bearer/JWT/known-key/high-entropy strings only; safe to
     * apply to JSON text (replacements contain no quotes).
     */
    static String redactBearer(String text) {
        if (text == null) return null;
        String result = BEARER.matcher(text).replaceAll("Bearer " + REDACTED);
        result = JWT.matcher(result).replaceAll(REDACTED);
        result = KNOWN_KEY.matcher(result).replaceAll(REDACTED);
        return redactHighEntropy(result);
    }

    /** Redact bearer tokens and secret name=value pairs in free text. */
    static String redactText(String text) {
        if (text == null) return null;
        String result = redactBearer(text);
        return NAME_VALUE.matcher(result)
                .replaceAll("$1$2" + REDACTED);
    }

    private static String redactHighEntropy(String text) {
        Matcher matcher = TOKEN_CANDIDATE.matcher(text);
        StringBuilder out = null;
        while (matcher.find()) {
            if (!looksHighEntropy(matcher.group())) continue;
            if (out == null) out = new StringBuilder(text.length());
            matcher.appendReplacement(out,
                    Matcher.quoteReplacement(REDACTED));
        }
        if (out == null) return text;
        matcher.appendTail(out);
        return out.toString();
    }

    /**
     * A long token mixing upper, lower and digits (or hex of key-like
     * length) with high Shannon entropy is treated as a credential
     * whatever field it was found under. Ordinary words, ids with
     * separators, and repeated-character strings do not qualify.
     */
    static boolean looksHighEntropy(String token) {
        if (token == null || token.length() < 24) return false;
        boolean upper = false, lower = false, digit = false;
        int[] counts = new int[128];
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c >= 'A' && c <= 'Z') upper = true;
            else if (c >= 'a' && c <= 'z') lower = true;
            else if (c >= '0' && c <= '9') digit = true;
            if (c < 128) counts[c]++;
        }
        int classes = (upper ? 1 : 0) + (lower ? 1 : 0) + (digit ? 1 : 0);
        boolean hexKey = token.length() >= 32 && classes <= 2
                && token.chars().allMatch(c -> (c >= '0' && c <= '9')
                        || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'));
        if (classes < 3 && !hexKey) return false;
        double entropy = 0;
        for (int count : counts) {
            if (count == 0) continue;
            double p = (double) count / token.length();
            entropy -= p * (Math.log(p) / Math.log(2));
        }
        return entropy >= 3.5;
    }

    /** Name tokens: camelCase and non-alphanumeric boundaries, lower-cased. */
    static List<String> tokens(String name) {
        if (name == null || name.isBlank()) return List.of();
        String spaced = name.replaceAll("([a-z0-9])([A-Z])", "$1 $2")
                .replaceAll("([A-Z]+)([A-Z][a-z])", "$1 $2");
        List<String> tokens = new ArrayList<>();
        for (String raw : spaced.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (!raw.isEmpty()) tokens.add(raw);
        }
        return tokens;
    }
}
