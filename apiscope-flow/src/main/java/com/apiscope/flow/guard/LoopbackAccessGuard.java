package com.apiscope.flow.guard;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * Loopback-only caller check shared by the Flow Tracer and API Testing
 * execute endpoints. Both make the server issue HTTP requests to itself
 * and the module has no authentication of its own, so they are restricted
 * to loopback callers unless {@code apiscope.flow.allow-remote-access=true}
 * is set (only safe when the host app provides its own authentication in
 * front of {@code /apiscope/api/**}).
 *
 * <p>The check uses the connection's remote address only —
 * {@code X-Forwarded-For} is deliberately not trusted, so behind a
 * same-host reverse proxy every caller looks like loopback and the
 * proxy/host app must enforce access control. Fails closed: an
 * unparseable/absent remote address is treated as remote.</p>
 */
public class LoopbackAccessGuard {

    private static final Logger log = LoggerFactory.getLogger(LoopbackAccessGuard.class);

    private final boolean allowRemoteAccess;
    private final String featureName;

    public LoopbackAccessGuard(boolean allowRemoteAccess, String featureName) {
        this.allowRemoteAccess = allowRemoteAccess;
        this.featureName = featureName;
    }

    public boolean isCallerAllowed(HttpServletRequest httpRequest) {
        if (allowRemoteAccess) return true;
        try {
            String remoteAddr = httpRequest != null ? httpRequest.getRemoteAddr() : null;
            if (remoteAddr == null || remoteAddr.isBlank()) return false;
            // getRemoteAddr() returns an IP literal from the container, so
            // getByName parses it without a DNS lookup.
            boolean loopback = InetAddress.getByName(remoteAddr.trim()).isLoopbackAddress();
            if (!loopback) {
                log.warn("{}: rejected non-loopback caller {}", featureName, remoteAddr);
            }
            return loopback;
        } catch (UnknownHostException | RuntimeException e) {
            log.warn("{}: could not verify caller address, rejecting: {}",
                    featureName, e.toString());
            return false;
        }
    }

    /** Plain-English rejection message naming the opt-in property. */
    public String rejectionMessage() {
        return featureName + " is restricted to loopback callers; "
                + "set apiscope.flow.allow-remote-access=true to allow remote access";
    }
}
