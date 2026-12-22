package com.apiscope.flow.guard;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * Loopback-only caller check for the read-only trace/span/graph endpoints
 * (flow trace stream, merged traces, peer spans, topology graph). The
 * mutating execute endpoints use {@link MutatingAccessGuard} instead
 * (loopback, admin token, or login); trace reads deliberately do
 * <em>not</em> accept the admin token or a login, so their access is
 * never broadened by the execute policy.
 *
 * <p>{@code apiscope.flow.allow-remote-access=true} does <em>not</em>
 * open these reads: that opt-out is scoped to the execute endpoints
 * only, exactly as documented. (The peer-span endpoint additionally
 * accepts a valid peer token — see {@code TraceController}.)</p>
 *
 * <p>The client address is resolved with {@link FlowClientIpResolver},
 * the same resolver the mutating guard uses: {@code X-Forwarded-For} is
 * honoured only when the immediate peer is listed in
 * {@code apiscope.rate-limit.trusted-proxies}, and an all-trusted chain
 * fails closed. Behind a same-host reverse proxy that is <em>not</em>
 * listed as trusted, every caller still looks like loopback, so list
 * the proxy as trusted or enforce access control in the proxy/host app.
 * Fails closed: an unparseable/absent address is treated as remote.</p>
 */
public class LoopbackAccessGuard {

    private static final Logger log = LoggerFactory.getLogger(LoopbackAccessGuard.class);

    private final String featureName;
    private final FlowClientIpResolver clientIpResolver;
    /** Denial warnings: one per minute, rest counted (no log flood). */
    private final DenialLogThrottle denialLog = new DenialLogThrottle();

    /** Read guard honouring the configured trusted-proxy list. */
    public LoopbackAccessGuard(String featureName, List<String> trustedProxies) {
        this.featureName = featureName;
        this.clientIpResolver = new FlowClientIpResolver(trustedProxies);
    }

    /** Read guard with no trusted proxies (socket address only). */
    public LoopbackAccessGuard(String featureName) {
        this(featureName, List.of());
    }

    /**
     * Compatibility constructor. The {@code allowRemoteAccess} flag is
     * deliberately ignored: it opens only the execute endpoints, never
     * trace/graph reads.
     *
     * @deprecated use {@link #LoopbackAccessGuard(String, List)} so the
     * trusted-proxy list is honoured
     */
    @Deprecated
    public LoopbackAccessGuard(boolean allowRemoteAccess, String featureName) {
        this(featureName, List.of());
    }

    public boolean isCallerAllowed(HttpServletRequest httpRequest) {
        boolean loopback = httpRequest != null
                && clientIpResolver.isLoopbackClient(httpRequest);
        if (!loopback) {
            long suppressed = denialLog.acquire();
            if (suppressed >= 0) {
                log.warn("{}: rejected non-loopback caller {}{}", featureName,
                        httpRequest == null ? null
                                : httpRequest.getRemoteAddr(),
                        DenialLogThrottle.suppressedSuffix(suppressed));
            }
        }
        return loopback;
    }

    /** Plain-English rejection message; names the real fixes only. */
    public String rejectionMessage() {
        return featureName + " reads are restricted to loopback callers for "
                + "safety, so this request was not served. Open APIScope on "
                + "the computer running the app (localhost) to use it. Note "
                + "that apiscope.flow.allow-remote-access=true opens only the "
                + "execute endpoints, not trace or graph reads.";
    }
}
