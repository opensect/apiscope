package com.apiscope.core.scanner;

import com.apiscope.core.scanner.ApiEndpointMetadata.RequestBodyField;
import com.example.fixtures.ResponseSchemaFixtures.ResponseSchemaController;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.util.pattern.PathPatternParser;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end response schema: a full scan populates {@code responseFields}
 * per return-type shape while {@code responseType} rendering stays as
 * before (ResponseEntity unwrapped, Page/wrapper names kept).
 */
class ResponseSchemaScannerTest {

    private List<ApiEndpointMetadata> scan() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(ResponseSchemaController.class);
            context.refresh();
            RequestMappingHandlerMapping mapping = new RequestMappingHandlerMapping();
            mapping.setApplicationContext(context);
            mapping.setPatternParser(new PathPatternParser());
            mapping.afterPropertiesSet();
            ApiMetadataScanner scanner = new ApiMetadataScanner(
                    mapping, event -> { }, new MockEnvironment());
            scanner.onApplicationEvent(null);
            return scanner.getScannedEndpoints();
        }
    }

    private static ApiEndpointMetadata endpoint(List<ApiEndpointMetadata> endpoints,
                                                String methodName) {
        return endpoints.stream()
                .filter(e -> e.methodName().equals(methodName)).findFirst().orElseThrow();
    }

    private static List<String> names(List<RequestBodyField> fields) {
        return fields.stream().map(RequestBodyField::name).toList();
    }

    @Test
    void scanPopulatesResponseFieldsPerReturnShape() {
        List<ApiEndpointMetadata> endpoints = scan();
        assertThat(endpoints).hasSize(6);

        ApiEndpointMetadata user = endpoint(endpoints, "user");
        assertThat(user.responseType()).isEqualTo("UserView");
        assertThat(names(user.responseFields())).containsExactly("user_name", "address");
        assertThat(user.responseFields().get(0).required()).isTrue();
        assertThat(names(user.responseFields().get(1).fields()))
                .containsExactly("city");

        ApiEndpointMetadata users = endpoint(endpoints, "users");
        assertThat(users.responseType()).isEqualTo("List<UserView>");
        assertThat(names(users.responseFields())).containsExactly("user_name", "address");

        // Page<T> keeps its name in responseType; fields are the element's.
        ApiEndpointMetadata page = endpoint(endpoints, "page");
        assertThat(page.responseType()).isEqualTo("Page<UserView>");
        assertThat(names(page.responseFields())).containsExactly("user_name", "address");

        ApiEndpointMetadata wrapped = endpoint(endpoints, "wrapped");
        assertThat(wrapped.responseType()).isEqualTo("ApiResponse<UserView>");
        assertThat(names(wrapped.responseFields())).containsExactly("success", "data");
        RequestBodyField data = wrapped.responseFields().get(1);
        assertThat(data.type()).isEqualTo("UserView");
        assertThat(names(data.fields())).containsExactly("user_name", "address");

        ApiEndpointMetadata map = endpoint(endpoints, "map");
        assertThat(map.responseType()).isEqualTo("Map<String, Object>");
        assertThat(map.responseFields()).isEmpty();

        ApiEndpointMetadata none = endpoint(endpoints, "none");
        assertThat(none.responseType()).isEqualTo("void");
        assertThat(none.responseFields()).isEmpty();
    }

    @Test
    void responseFieldsReachTheEmbeddedDocumentText() {
        ApiEndpointMetadata user = endpoint(scan(), "user");

        assertThat(user.toLlmReadableText())
                .contains("Response Fields")
                .contains("user_name (String, required, NotBlank)")
                .contains("address.city (String)");
    }
}
