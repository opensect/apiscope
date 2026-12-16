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
                        .collect(Collectors.toUnmodifiableSet());
    }

    public Optional<String> resolve(HttpServletRequest request) {
        if (request == null) return Optional.empty();
        String remoteAddr = request.getRemoteAddr();
        if (remoteAddr == null || remoteAddr.isBlank()) return Optional.empty();
        remoteAddr = remoteAddr.strip();
        if (!trustedProxies.contains(remoteAddr)) return Optional.of(remoteAddr);

        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded == null || forwarded.isBlank()) return Optional.of(remoteAddr);

        List<String> chain = new ArrayList<>();
        for (String hop : forwarded.split(",")) {
            String trimmed = hop.strip();
            if (!trimmed.isEmpty()) chain.add(trimmed);
        }
        chain.add(remoteAddr);

        int index = chain.size() - 1;
        while (index > 0 && trustedProxies.contains(chain.get(index))) {
            index--;
        }
        return Optional.of(chain.get(index));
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
