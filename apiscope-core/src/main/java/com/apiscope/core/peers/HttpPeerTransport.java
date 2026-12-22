package com.apiscope.core.peers;

import javax.net.ssl.SSLException;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Map;

/**
 * Default {@link PeerHttpTransport} over {@link HttpURLConnection}:
 * connect/read timeouts from configuration, redirects never followed
 * (a redirect could bounce the peer token to an unconfigured host),
 * default TLS verification for https peers, and the body is read with a
 * hard byte cap plus an overall deadline so a slow or oversized peer
 * response cannot stall or exhaust the host app.
 */
public final class HttpPeerTransport implements PeerHttpTransport {

    private final PeerProxy proxy;

    /** Environment-proxy resolution only (no configured property). */
    public HttpPeerTransport() {
        this(new PeerProxy(null, java.util.List.of(), System.getenv()));
    }

    HttpPeerTransport(PeerProxy proxy) {
        this.proxy = proxy;
    }

    /** Transport honouring apiscope.peer-proxy / peer-no-proxy. */
    public HttpPeerTransport(
            com.apiscope.core.config.ApiScopeProperties properties) {
        this(PeerProxy.from(properties));
    }

    @Override
    public Response get(URI uri, Map<String, String> headers,
                        Duration timeout, int maxResponseBytes)
            throws PeerFetchException {
        int timeoutMs = (int) Math.max(100, timeout.toMillis());
        HttpURLConnection connection = null;
        try {
            // Never through a JVM-wide proxy: the peer token must
            // not transit a proxy configured for other traffic. A
            // proxy is used only when the operator configured one
            // for peers (property or HTTP(S)_PROXY environment).
            connection = (HttpURLConnection) uri.toURL()
                    .openConnection(proxy.forUri(uri));
            connection.setRequestMethod("GET");
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(timeoutMs);
            connection.setReadTimeout(timeoutMs);
            connection.setUseCaches(false);
            headers.forEach(connection::setRequestProperty);
            int status = connection.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                // Error/redirect bodies are not read: they are not needed
                // and could be arbitrarily large.
                return new Response(status, new byte[0]);
            }
            return new Response(status,
                    readCapped(connection, timeout, maxResponseBytes));
        } catch (IOException ex) {
            throw failure(uri, ex, proxy.usesProxy(uri));
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    /**
     * Plain-English failure with the likely corporate-network cause
     * and remedy. A blocked peer fails visibly; APIScope never routes
     * around a firewall on its own.
     */
    static PeerFetchException failure(URI uri, IOException ex,
                                      boolean usesProxy) {
        if (ex instanceof SocketTimeoutException) {
            return new PeerFetchException("The peer at " + authority(uri)
                    + " did not respond in time. Check the peer is "
                    + "running and no firewall is silently dropping "
                    + "the connection"
                    + (usesProxy
                            ? ", and that the configured proxy can reach it."
                            : "."));
        }
        if (ex instanceof UnknownHostException) {
            return new PeerFetchException("The peer host name "
                    + uri.getHost() + " could not be resolved. Check "
                    + "the peer address and internal DNS, or use an "
                    + "address this service can resolve.");
        }
        if (ex instanceof ConnectException) {
            return new PeerFetchException("The peer at " + authority(uri)
                    + " refused or blocked the connection. Check the "
                    + "peer is running and the firewall allows outbound "
                    + "TCP to " + authority(uri)
                    + (usesProxy
                            ? " through the configured proxy."
                            : ", or configure apiscope.peer-proxy if "
                                    + "peer traffic must go through a "
                                    + "corporate proxy."));
        }
        if (ex instanceof SSLException) {
            return new PeerFetchException("The secure connection to the "
                    + "peer at " + authority(uri) + " failed. Check the "
                    + "peer certificate is trusted by this JVM (corporate "
                    + "CA certificates must be in the JVM truststore).");
        }
        return new PeerFetchException("The peer request to "
                + authority(uri) + " failed.");
    }

    /** host:port of the configured peer (never credentials/path). */
    private static String authority(URI uri) {
        int port = uri.getPort() > 0 ? uri.getPort()
                : "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
        return uri.getHost() + ":" + port;
    }

    private byte[] readCapped(HttpURLConnection connection, Duration timeout,
                              int maxResponseBytes)
            throws IOException, PeerFetchException {
        long deadline = System.nanoTime() + timeout.toNanos();
        try (InputStream in = connection.getInputStream()) {
            byte[] buffer = new byte[Math.min(8192, maxResponseBytes + 1)];
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            int read;
            while ((read = in.read(buffer)) != -1) {
                if (out.size() + read > maxResponseBytes) {
                    throw new PeerFetchException(
                            "The peer response was larger than the configured limit.");
                }
                out.write(buffer, 0, read);
                if (System.nanoTime() > deadline) {
                    throw new PeerFetchException("The peer did not respond in time.");
                }
            }
            return out.toByteArray();
        }
    }
}
