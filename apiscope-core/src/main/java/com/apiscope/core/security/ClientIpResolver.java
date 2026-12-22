package com.apiscope.core.security;

import jakarta.servlet.http.HttpServletRequest;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Resolves the client IP for protection and rate-limit decisions.
 *
 * <p>The client IP is the socket remote address. {@code X-Forwarded-For} is
 * honoured only when the immediate peer is a configured trusted proxy
 * ({@code apiscope.rate-limit.trusted-proxies}); otherwise any client could
 * spoof the header — for example claiming to be {@code 127.0.0.1} — and walk
 * straight past the loopback check. When the header is trusted, the chain is
 * walked from the right (closest hop first), skipping trusted proxies; the
 * first untrusted address is the client.</p>
 *
 * <p>Behind a same-host reverse proxy that is <em>not</em> listed as a trusted
 * proxy, every caller appears as loopback and is allowed: list the proxy in
 * {@code apiscope.rate-limit.trusted-proxies} (so the real client address is
 * used) or enforce access control in the proxy/host app. Fails closed: a
 * missing or unparseable address is never treated as loopback, and hostnames
 * are rejected instead of being resolved (no DNS lookup on caller input).</p>
 */
public class ClientIpResolver {

    private final Set<String> trustedProxies;

    public ClientIpResolver(List<String> trustedProxies) {
        this.trustedProxies = trustedProxies == null ? Set.of()
                : trustedProxies.stream()
                        .filter(Objects::nonNull)
                        .map(String::strip)
                        .filter(proxy -> !proxy.isEmpty())
                        .map(ClientIpResolver::normaliseAddress)
                        .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * Canonical form for comparison: brackets/zone/port stripped, IPv6
     * compressed, IPv4-mapped IPv6 ({@code ::ffff:127.0.0.1}) folded to
     * IPv4 — so a trusted proxy listed in one form matches in another.
     * Non-literals are returned trimmed but otherwise unchanged.
     */
    static String normaliseAddress(String address) {
        if (address == null) return "";
        String value = address.strip();
        if (value.startsWith("[") && value.endsWith("]")) {
            value = value.substring(1, value.length() - 1);
        }
        int zone = value.indexOf('%');
        if (zone >= 0) value = value.substring(0, zone);
        // IPv4 with port, as some proxies append: 203.0.113.7:1234
        if (value.matches("\\d+\\.\\d+\\.\\d+\\.\\d+:\\d+")) {
            value = value.substring(0, value.lastIndexOf(':'));
        }
        if (!isIpLiteral(value)) return value;
        try {
            byte[] bytes = InetAddress.getByName(value).getAddress();
            if (bytes.length == 16 && isV4Mapped(bytes)) {
                return (bytes[12] & 0xff) + "." + (bytes[13] & 0xff) + "."
                        + (bytes[14] & 0xff) + "." + (bytes[15] & 0xff);
            }
            return InetAddress.getByAddress(bytes).getHostAddress()
                    .toLowerCase(java.util.Locale.ROOT);
        } catch (UnknownHostException | RuntimeException ex) {
            return value;
        }
    }

    private static boolean isV4Mapped(byte[] bytes) {
        for (int i = 0; i < 10; i++) if (bytes[i] != 0) return false;
        return bytes[10] == (byte) 0xff && bytes[11] == (byte) 0xff;
    }

    /**
     * The resolved client address, or empty when the request carries no
     * usable remote address.
     */
    /** Longest X-Forwarded-For header considered; longer fails closed. */
    static final int MAX_FORWARDED_LENGTH = 4096;
    /** Most chain hops considered (rightmost ones decide the client). */
    static final int MAX_FORWARDED_HOPS = 32;

    public Optional<String> resolve(HttpServletRequest request) {
        if (request == null) return Optional.empty();
        String remoteAddr = request.getRemoteAddr();
        if (remoteAddr == null || remoteAddr.isBlank()) return Optional.empty();
        remoteAddr = normaliseAddress(remoteAddr);
        // Only IP literals are identities: a hostname or junk value
        // must not become a rate-limit key, a trusted-proxy match or
        // a loopback claim. Fail closed (unknown caller).
        if (!isIpLiteral(remoteAddr)) return Optional.empty();
        if (!trustedProxies.contains(remoteAddr)) return Optional.of(remoteAddr);

        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded == null || forwarded.isBlank()) return Optional.of(remoteAddr);
        if (forwarded.length() > MAX_FORWARDED_LENGTH) {
            return Optional.empty();
        }

        List<String> chain = new ArrayList<>();
        for (String hop : forwarded.split(",")) {
            String trimmed = hop.strip();
            if (!trimmed.isEmpty()) chain.add(normaliseAddress(trimmed));
        }
        if (chain.size() > MAX_FORWARDED_HOPS) {
            chain = new ArrayList<>(chain.subList(
                    chain.size() - MAX_FORWARDED_HOPS, chain.size()));
        }
        chain.add(remoteAddr);

        int index = chain.size() - 1;
        while (index > 0 && trustedProxies.contains(chain.get(index))) {
            index--;
        }
        if (trustedProxies.contains(chain.get(index))) {
            // Every hop is a trusted proxy: the real client is not in the
            // chain at all. Fail closed (unknown, never loopback) instead
            // of mistaking the leftmost proxy for the client.
            return Optional.empty();
        }
        String client = chain.get(index);
        return isIpLiteral(client) ? Optional.of(client)
                : Optional.empty();
    }

    /** True only when the resolved client address is a loopback IP literal. */
    public boolean isLoopbackClient(HttpServletRequest request) {
        return resolve(request).map(ClientIpResolver::isLoopbackLiteral).orElse(false);
    }

    /**
     * Loopback check for an IP literal. Anything that is not a plain IPv4 or
     * IPv6 literal (hostnames such as {@code localhost}, malformed octets,
     * zone ids) is rejected without a DNS lookup.
     */
    static boolean isLoopbackLiteral(String address) {
        if (address == null || !isIpLiteral(address)) return false;
        try {
            return InetAddress.getByName(address).isLoopbackAddress();
        } catch (UnknownHostException | RuntimeException e) {
            return false;
        }
    }

    private static boolean isIpLiteral(String address) {
        if (address.contains(":")) {
            // IPv6 literal: hex digits, colons and dots (v4-mapped tail) only.
            for (int i = 0; i < address.length(); i++) {
                char c = address.charAt(i);
                boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')
                        || (c >= 'A' && c <= 'F') || c == ':' || c == '.';
                if (!ok) return false;
            }
            return true;
        }
        String[] octets = address.split("\\.", -1);
        if (octets.length != 4) return false;
        for (String octet : octets) {
            if (octet.isEmpty() || octet.length() > 3) return false;
            // Reject leading zeros ("0177.0.0.1") — parsers disagree on them.
            if (octet.length() > 1 && octet.charAt(0) == '0') return false;
            int value = 0;
            for (int i = 0; i < octet.length(); i++) {
                char c = octet.charAt(i);
                if (c < '0' || c > '9') return false;
                value = value * 10 + (c - '0');
            }
            if (value > 255) return false;
        }
        return true;
    }
}
