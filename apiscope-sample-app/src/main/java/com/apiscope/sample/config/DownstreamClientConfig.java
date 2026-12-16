package com.apiscope.sample.config;

import com.apiscope.sample.client.BillingFeignApi;
import com.apiscope.sample.client.FeignBillingClient;
import com.apiscope.sample.client.RestClientBillingClient;
import com.apiscope.sample.client.RestTemplateBillingClient;
import com.apiscope.sample.client.WebClientBillingClient;
import feign.Request;
import feign.Retryer;
import io.netty.channel.ChannelOption;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;

/**
 * Builds the four downstream HTTP clients from Boot's auto-configured
 * builders — never {@code new RestTemplate()} / {@code WebClient.create()}
 * in business code. Using the builders is what lets auto-registered
 * customizers apply (for example APIScope's trace-propagation interceptors
 * when tracing is enabled, or a real project's auth/logging interceptors),
 * while base URL and timeouts come from {@link DownstreamProperties}.
 */
@Configuration
@EnableFeignClients(basePackageClasses = BillingFeignApi.class)
public class DownstreamClientConfig {

    @Bean
    public RestTemplateBillingClient restTemplateBillingClient(
            RestTemplateBuilder builder, DownstreamProperties properties) {
        return new RestTemplateBillingClient(
                builder.connectTimeout(properties.connectTimeout())
                        .readTimeout(properties.readTimeout())
                        .build(),
                properties.baseUrl());
    }

    @Bean
    public RestClientBillingClient restClientBillingClient(
            RestClient.Builder builder, DownstreamProperties properties) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(properties.connectTimeout());
        requestFactory.setReadTimeout(properties.readTimeout());
        return new RestClientBillingClient(builder.clone()
                .baseUrl(properties.baseUrl())
                .requestFactory(requestFactory)
                .build());
    }

    @Bean
    public WebClientBillingClient webClientBillingClient(
            WebClient.Builder builder, DownstreamProperties properties) {
        HttpClient httpClient = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS,
                        (int) properties.connectTimeout().toMillis())
                .responseTimeout(properties.readTimeout());
        WebClient webClient = builder.clone()
                .baseUrl(properties.baseUrl())
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                .build();
        return new WebClientBillingClient(webClient, properties.readTimeout());
    }

    @Bean
    public FeignBillingClient feignBillingClient(BillingFeignApi billingFeignApi) {
        return new FeignBillingClient(billingFeignApi);
    }

    /** Feign timeouts from the same configuration as every other client. */
    @Bean
    public Request.Options feignRequestOptions(DownstreamProperties properties) {
        return new Request.Options(properties.connectTimeout(),
                properties.readTimeout(), true);
    }

    /**
     * No silent Feign retries: a failed downstream call fails fast into
     * the demo's 502. Real services tune this (with idempotency keys,
     * retries of safe calls are reasonable) — silently retrying by
     * default is how cascading timeouts start.
     */
    @Bean
    public Retryer feignRetryer() {
        return Retryer.NEVER_RETRY;
    }
}
