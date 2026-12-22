package com.apiscope.core.peers;

import javax.net.ssl.SSLException;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.Proxy;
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

    @Override
    public Response get(URI uri, Map<String, String> headers,
                        Duration timeout, int maxResponseBytes)
            throws PeerFetchException {
        int timeoutMs = (int) Math.max(100, timeout.toMillis());
        HttpURLConnection connection = null;
        try {
            // Never through a JVM-wide proxy: the peer token must
            // not transit a proxy configured for other traffic.
            connection = (HttpURLConnection) uri.toURL()
                    .openConnection(Proxy.NO_PROXY);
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
        } catch (SocketTimeoutException ex) {
            throw new PeerFetchException("The peer did not respond in time.");
        } catch (ConnectException | UnknownHostException ex) {
            throw new PeerFetchException("The peer could not be reached.");
        } catch (SSLException ex) {
            throw new PeerFetchException("The secure connection to the peer failed.");
        } catch (IOException ex) {
            throw new PeerFetchException("The peer request failed.");
        } finally {
            if (connection != null) connection.disconnect();
        }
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
