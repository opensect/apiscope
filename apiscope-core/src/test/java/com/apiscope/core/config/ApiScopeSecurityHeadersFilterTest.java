package com.apiscope.core.config;

import jakarta.servlet.FilterChain;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class ApiScopeSecurityHeadersFilterTest {

    private final ApiScopeSecurityHeadersFilter filter = new ApiScopeSecurityHeadersFilter();

    private MockHttpServletResponse run(String uri) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);
        filter.doFilter(request, response, chain);
        verify(chain).doFilter(request, response);
        return response;
    }

    @Test
    void apiResponsesGetSecurityHeadersAndNoStore() throws Exception {
        MockHttpServletResponse response = run("/apiscope/api/status");

        assertThat(response.getHeader("Content-Security-Policy"))
                .contains("default-src 'self'")
                .contains("script-src 'self'")
                .contains("frame-ancestors 'none'")
                .doesNotContain("unsafe-inline");
        assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(response.getHeader("X-Frame-Options")).isEqualTo("DENY");
        assertThat(response.getHeader("Referrer-Policy")).isEqualTo("no-referrer");
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
    }

    @Test
    void uiResponsesGetHeadersWithoutNoStore() throws Exception {
        MockHttpServletResponse response = run("/apiscope/index.html");

        assertThat(response.getHeader("Content-Security-Policy")).isNotNull();
        assertThat(response.getHeader("Cache-Control")).isNull();
    }

    @Test
    void hostAppResponsesAreUntouched() throws Exception {
        MockHttpServletResponse response = run("/api/users");

        assertThat(response.getHeader("Content-Security-Policy")).isNull();
        assertThat(response.getHeader("X-Frame-Options")).isNull();
        assertThat(response.getHeader("Cache-Control")).isNull();
    }

    @Test
    void existingHostHeadersWin() throws Exception {
        MockHttpServletRequest request =
                new MockHttpServletRequest("GET", "/apiscope/api/chat");
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setHeader("Content-Security-Policy", "default-src 'none'");

        filter.doFilter(request, response, mock(FilterChain.class));

        assertThat(response.getHeader("Content-Security-Policy"))
                .isEqualTo("default-src 'none'");
    }

    @Test
    void encodedAndSemicolonVariantsStillGetHeaders() throws Exception {
        for (String uri : List.of("/apiscope/api/%73tatus",
                "/apiscope/api/status;foo", "/%61piscope/api/status")) {
            MockHttpServletResponse response = run(uri);
            assertThat(response.getHeader("Content-Security-Policy"))
                    .as(uri).isNotNull();
            assertThat(response.getHeader("Cache-Control"))
                    .as(uri).isEqualTo("no-store");
        }
    }

}
