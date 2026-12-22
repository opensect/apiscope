package com.apiscope.core.config;

import com.apiscope.core.security.RequestPaths;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Set;

/**
 * Caps request bodies on APIScope's own API
 * ({@code POST/PUT/PATCH /apiscope/api/**},
 * {@code apiscope.security.max-request-body-kb}) so a huge or
 * endless body cannot exhaust host memory before a controller or
 * Jackson ever sees it. The body is read once, up to the cap, and
 * replayed to the rest of the chain; over-cap requests get a plain
 * 413 {@code {error, kind}}. Host-app paths pass through untouched.
 */
@Component
public class RequestBodyLimitFilter extends OncePerRequestFilter {

    private static final Set<String> BODY_METHODS =
            Set.of("POST", "PUT", "PATCH");

    private final int maxBodyBytes;

    public RequestBodyLimitFilter(ApiScopeProperties properties) {
        this.maxBodyBytes = properties.security().maxRequestBodyKb() * 1024;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain)
            throws ServletException, IOException {
        String method = request.getMethod();
        String path = RequestPaths.pathWithinApp(request);
        if (method == null || !BODY_METHODS.contains(
                method.toUpperCase(java.util.Locale.ROOT))
                || !path.startsWith("/apiscope/api/")) {
            filterChain.doFilter(request, response);
            return;
        }
        if (request.getContentLengthLong() > maxBodyBytes) {
            reject(response);
            return;
        }
        byte[] body = request.getInputStream()
                .readNBytes(maxBodyBytes + 1);
        if (body.length > maxBodyBytes) {
            reject(response);
            return;
        }
        filterChain.doFilter(new ReplayRequest(request, body), response);
    }

    private void reject(HttpServletResponse response) throws IOException {
        response.setStatus(HttpStatus.PAYLOAD_TOO_LARGE.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"error\":\"The request body is too "
                + "large for the APIScope API. Send a smaller request, "
                + "or raise apiscope.security.max-request-body-kb.\","
                + "\"kind\":\"payload-too-large\"}");
    }

    /** Request wrapper replaying the already-read, capped body. */
    private static final class ReplayRequest
            extends HttpServletRequestWrapper {

        private final byte[] body;

        ReplayRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream bytes = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public int read() {
                    return bytes.read();
                }

                @Override
                public int read(byte[] buffer, int offset, int length) {
                    return bytes.read(buffer, offset, length);
                }

                @Override
                public boolean isFinished() {
                    return bytes.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new IllegalStateException(
                            "Async body reads are not supported here");
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            String encoding = getCharacterEncoding();
            return new BufferedReader(new InputStreamReader(
                    getInputStream(),
                    encoding == null ? StandardCharsets.UTF_8
                            : java.nio.charset.Charset.forName(encoding)));
        }

        @Override
        public int getContentLength() {
            return body.length;
        }

        @Override
        public long getContentLengthLong() {
            return body.length;
        }
    }
}
