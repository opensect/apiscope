package com.apiscope.core.aiservice;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

/**
 * Production {@link AiServiceTransport} on the JDK HTTP client. The AI
 * service is a local companion process, so connections never go
 * through a JVM-wide HTTP proxy configured for other traffic — that
 * also keeps the service token and forwarded provider keys off any
 * proxy.
 */
final class JdkAiServiceTransport implements AiServiceTransport {

    private final HttpClient http;

    JdkAiServiceTransport(Duration connectTimeout) {
        this.http = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .proxy(HttpClient.Builder.NO_PROXY)
                .build();
    }

    @Override
    public Response send(Request request)
            throws IOException, InterruptedException {
        HttpResponse<String> response = http.send(toHttpRequest(request),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Response(response.statusCode(), response.body());
    }

    @Override
    public CompletableFuture<StreamResponse> sendStream(Request request) {
        return http.sendAsync(toHttpRequest(request),
                        HttpResponse.BodyHandlers.ofLines())
                .thenApply(response -> new StreamResponse(
                        response.statusCode(), response.body()));
    }

    private HttpRequest toHttpRequest(Request request) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(request.uri())
                .timeout(request.timeout());
        request.headers().forEach(builder::header);
        if ("GET".equals(request.method())) {
            builder.GET();
        } else {
            builder.method(request.method(),
                    HttpRequest.BodyPublishers.ofString(
                            request.body() == null ? "" : request.body(),
                            StandardCharsets.UTF_8));
        }
        return builder.build();
    }
}
