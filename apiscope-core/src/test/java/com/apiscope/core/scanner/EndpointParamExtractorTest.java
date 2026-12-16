package com.apiscope.core.scanner;

import com.example.fixtures.ScannerStyleFixtures.CreateUser;
import com.example.fixtures.ScannerStyleFixtures.GreetingController;
import com.example.fixtures.ScannerStyleFixtures.UserController;
import org.junit.jupiter.api.Test;
import org.springframework.web.method.HandlerMethod;

import static org.assertj.core.api.Assertions.assertThat;

class EndpointParamExtractorTest {

    private HandlerMethod handler(Object bean, String method, Class<?>... params)
            throws Exception {
        return new HandlerMethod(bean, bean.getClass().getDeclaredMethod(method, params));
    }

    @Test
    void extractsPathHeaderCookieAndQueryParams() throws Exception {
        HandlerMethod hm = handler(new UserController(), "get",
                long.class, String.class, String.class, int.class);

        var params = EndpointParamExtractor.extract(hm, "/api/users/{id:\\d+}");

        assertThat(params.pathParams()).containsExactly("id");
        assertThat(params.headerParams()).containsExactly(
                new ApiEndpointMetadata.ParamInfo("X-Tenant", true));
        assertThat(params.cookieParams()).containsExactly(
                new ApiEndpointMetadata.ParamInfo("session", false));
        assertThat(params.optionalQueryParams()).containsExactly("size");
    }

    @Test
    void extractsBodyFieldsWithConstraints() throws Exception {
        HandlerMethod hm = handler(new UserController(), "create", CreateUser.class);

        var params = EndpointParamExtractor.extract(hm, "/api/users");

        assertThat(params.requestBodyType()).isEqualTo("CreateUser");
        assertThat(params.requestBodyFields()).extracting(f -> f.name())
                .containsExactly("name", "email", "bio");
        assertThat(params.requestBodyFields().get(0).required()).isTrue();
        assertThat(params.requestBodyFields().get(0).constraints())
                .contains("NotBlank");
        assertThat(params.requestBodyFields().get(1).constraints()).contains("Email");
        assertThat(params.requestBodyFields().get(2).constraints())
                .anyMatch(c -> c.startsWith("Size("));
    }

    @Test
    void multipartFileBecomesBodyField() throws Exception {
        HandlerMethod hm = handler(new UserController(), "upload",
                org.springframework.web.multipart.MultipartFile.class);

        var params = EndpointParamExtractor.extract(hm, "/api/users/upload");

        assertThat(params.requestBodyType()).isEqualTo("multipart/form-data");
        assertThat(params.requestBodyFields()).extracting(f -> f.name() + ":" + f.type())
                .containsExactly("file:MultipartFile");
    }

    @Test
    void modelAttributeDtoFieldsExtracted() throws Exception {
        HandlerMethod hm = handler(new UserController(), "search", CreateUser.class);

        var params = EndpointParamExtractor.extract(hm, "/api/users/search");

        assertThat(params.requestBodyFields()).extracting(f -> f.name())
                .containsExactly("name", "email", "bio");
    }

    @Test
    void interfaceParamAnnotationsAreFound() throws Exception {
        HandlerMethod hm = handler(new GreetingController(), "greet", String.class);

        var params = EndpointParamExtractor.extract(hm, "/api/greeting");

        assertThat(params.requiredQueryParams()).containsExactly("name");
    }
}
