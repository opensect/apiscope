package com.apiscope.core.peers;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Parses peer entries ({@code label=http://billing:8080} or a plain base
 * URL) from operator configuration. Invalid entries are skipped with a
 * plain-English warning that never echoes the entry, so a bad entry can
 * neither break the host app nor leak internal host names into logs.
 * Unlabelled peers are named {@code peer-N} by position among the valid
 * peers — never by host name.
 */
public final class PeerConfigParser {

    private static final Logger log = LoggerFactory.getLogger(PeerConfigParser.class);
    private static final int MAX_LABEL_LENGTH = 100;

    private PeerConfigParser() {}

    public static List<PeerConfig> parse(List<String> entries) {
        Map<String, PeerConfig> byBaseUrl = new LinkedHashMap<>();
        if (entries == null) return List.of();
        for (String entry : entries) {
            Parsed parsed = parseEntry(entry);
            if (parsed == null) continue;
            // Duplicate base URLs fetch once; the first label wins.
            byBaseUrl.putIfAbsent(parsed.baseUrl(), new PeerConfig(
                    parsed.label(), null, parsed.baseUrl()));
        }
        List<PeerConfig> peers = new ArrayList<>();
        int position = 0;
        for (PeerConfig peer : byBaseUrl.values()) {
            position++;
            String display = peer.label() != null ? peer.label() : "peer-" + position;
            peers.add(new PeerConfig(peer.label(), display, peer.baseUrl()));
        }
        return List.copyOf(peers);
    }

    private record Parsed(String label, String baseUrl) {}

    private static Parsed parseEntry(String entry) {
        if (entry == null || entry.isBlank()) return null;
        String trimmed = entry.trim();
        String label = null;
        String url = trimmed;
        int schemeAt = trimmed.indexOf("://");
        if (schemeAt > 0) {
            int equals = trimmed.lastIndexOf('=', schemeAt);
            if (equals > 0) {
                label = trimmed.substring(0, equals).trim();
                url = trimmed.substring(equals + 1).trim();
            }
        }
        if (label != null && !isValidLabel(label)) {
            warnInvalid();
            return null;
        }
        String baseUrl = validBaseUrl(url);
        if (baseUrl == null) {
            warnInvalid();
            return null;
        }
        return new Parsed(label, baseUrl);
    }

    private static boolean isValidLabel(String label) {
        return !label.isBlank() && label.length() <= MAX_LABEL_LENGTH
                && label.chars().noneMatch(Character::isWhitespace)
                && label.chars().noneMatch(Character::isISOControl);
    }

    /** Normalised base URL, or null when not a safe http(s) base URL. */
    static String validBaseUrl(String url) {
        try {
            URI uri = URI.create(url);
            String scheme = uri.getScheme();
            boolean valid = ("http".equalsIgnoreCase(scheme)
                    || "https".equalsIgnoreCase(scheme))
                    && uri.getHost() != null
                    && uri.getUserInfo() == null
                    && uri.getRawQuery() == null
                    && uri.getRawFragment() == null;
            if (!valid) return null;
            String base = url;
            while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
            return base;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static void warnInvalid() {
        log.warn("[APIScope] Ignoring an invalid peer entry. Peers must be "
                + "http(s) base URLs, optionally written as label=url, "
                + "with no user name, password, query or fragment.");
    }
}
