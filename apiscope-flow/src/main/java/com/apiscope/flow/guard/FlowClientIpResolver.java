package com.apiscope.flow.guard;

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
 * Flow-module equivalent of the core client-IP resolver (this module has no
 * core dependency, so the small logic is duplicated rather than shared).
 *
 * <p>The client IP is the socket remote address. {@code X-Forwarded-For} is
 * honoured only when the immediate peer is a configured trusted proxy
 * ({@code apiscope.rate-limit.trusted-proxies}); otherwise a remote client
 * could spoof {@code X-Forwarded-For: 127.0.0.1} past the loopback check.
 * When trusted, the chain is walked from the right, skipping trusted
 * proxies; the first untrusted address is the client.</p>
 *
 * <p>Behind a same-host reverse proxy that is <em>not</em> listed as a
 * trusted proxy, every caller appears as loopback: list the proxy as
 * trusted (so the real client address is used) or enforce access control in
 * the proxy/host app. Fails closed: a missing/unparseable address or a
 * hostname is never treated as loopback (no DNS lookup on caller input).</p>
 */
public class FlowClientIpResolver {

    private final Set<String> trustedProxies;

    public FlowClientIpResolver(List<String> trustedProxies) {
        this.trustedProxies = trustedProxies == null ? Set.of()
                : trustedProxies.stream()
                        .filter(Objects::nonNull)
                        .map(String::strip)
                        .filter(proxy -> !proxy.isEmpty())
                        .map(FlowClientIpResolver::normaliseAddress)
                        .collect(Collectors.toUnmodifiableSet());
    }

    public Optional<String> resolve(HttpServletRequest request) {
        if (request == null) return Optional.empty();
        String remoteAddr = request.getRemoteAddr();
        if (remoteAddr == null || remoteAddr.isBlank()) return Optional.empty();
        remoteAddr = normaliseAddress(remoteAddr);
        if (!trustedProxies.contains(remoteAddr)) return Optional.of(remoteAddr);

        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded == null || forwarded.isBlank()) return Optional.of(remoteAddr);

        List<String> chain = new ArrayList<>();
        for (String hop : forwarded.split(",")) {
            String trimmed = hop.strip();
            if (!trimmed.isEmpty()) chain.add(normaliseAddress(trimmed));
        }
        chain.add(remoteAddr);

        int index = chain.size() - 1;
        while (index > 0 && trustedProxies.contains(chain.get(index))) {
            index--;
        }
        if (trustedProxies.contains(chain.get(index))) {
            // Every hop is a trusted proxy: the real client is not in the
            // chain at all. Fail closed (unknown, never loopback) instead
            // of mistaking the leftmost proxy for the client. Mirrors the
            // core ClientIpResolver semantics.
            return Optional.empty();
        }
        return Optional.of(chain.get(index));
    }

    /**
     * Canonical form for comparison: brackets/zone/port stripped, IPv6
     * compressed, IPv4-mapped IPv6 folded to IPv4 — so a trusted proxy
     * listed in one form matches in another. Non-literals are returned
     * trimmed but otherwise unchanged (never DNS-resolved).
     */
    static String normaliseAddress(String address) {
        if (address == null) return "";
        String value = address.strip();
        if (value.startsWith("[") && value.endsWith("]")) {
            value = value.substring(1, value.length() - 1);
        }
        int zone = value.indexOf('%');
        if (zone >= 0) value = value.substring(0, zone);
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

    /** True only when the resolved client address is a loopback IP literal. */
    public boolean isLoopbackClient(HttpServletRequest request) {
        return resolve(request).map(FlowClientIpResolver::isLoopbackLiteral).orElse(false);
    }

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
