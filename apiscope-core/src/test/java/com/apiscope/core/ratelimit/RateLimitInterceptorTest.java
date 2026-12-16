package com.apiscope.core.ratelimit;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RateLimitInterceptorTest {

    @Test
    void exhaustedBudgetReturns429WithErrorBody() throws Exception {
        RateLimiterService service = mock(RateLimiterService.class);
        when(service.tryConsume("127.0.0.1")).thenReturn(false);
        RateLimitInterceptor interceptor = new RateLimitInterceptor(service, List.of());
        MockHttpServletRequest request =
                new MockHttpServletRequest("POST", "/apiscope/api/testing/mock-data");
        request.setRemoteAddr("127.0.0.1");
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request, response, new Object());

        assertThat(allowed).isFalse();
        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getContentAsString()).contains("\"error\"");
    }

    @Test
    void forwardedForIgnoredUnlessProxyTrusted() throws Exception {
        RateLimiterService service = mock(RateLimiterService.class);
        when(service.tryConsume("203.0.113.10")).thenReturn(true);
        RateLimitInterceptor interceptor = new RateLimitInterceptor(service, List.of());
        MockHttpServletRequest request =
                new MockHttpServletRequest("POST", "/apiscope/api/chat");
        request.setRemoteAddr("203.0.113.10");
        request.addHeader("X-Forwarded-For", "1.2.3.4");

        assertThat(interceptor.preHandle(
                request, new MockHttpServletResponse(), new Object())).isTrue();
    }
}
