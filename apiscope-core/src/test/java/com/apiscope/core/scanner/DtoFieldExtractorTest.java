package com.apiscope.core.scanner;

import com.apiscope.core.scanner.ApiEndpointMetadata.RequestBodyField;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DtoFieldExtractorTest {

    record Address(String city, String zipCode) {}

    record CreateUser(String name, int age, Address address, List<String> tags) {}

    record AnnotatedUser(@NotBlank @JsonProperty("wire_name") String name,
                         @JsonIgnore String secret) {}

    static class Node {
        String label;
        Node child;
        static String ignoredStatic;
        transient String ignoredTransient;
    }

    static class Base {
        String id;
    }

    static class Child extends Base {
        String extra;
    }

    @Test
    void extractsRecordFieldsWithNestedDto() {
        List<RequestBodyField> fields = DtoFieldExtractor.extractRequestBody(CreateUser.class);

        assertThat(fields).extracting(RequestBodyField::name)
                .containsExactly("name", "age", "address", "tags");
        assertThat(fields.get(1).type()).isEqualTo("int");
        assertThat(fields.get(2).fields()).extracting(RequestBodyField::name)
                .containsExactly("city", "zipCode");
        assertThat(fields.get(3).type()).isEqualTo("List<String>");
    }

    @Test
    void recordComponentAnnotationsAreReadFromPropagatedElements() {
        // @NotBlank/@JsonProperty/@JsonIgnore do not target RECORD_COMPONENT:
        // on a record they land on the field/accessor, and must still be seen.
        List<RequestBodyField> fields = DtoFieldExtractor.extractRequestBody(AnnotatedUser.class);

        assertThat(fields).extracting(RequestBodyField::name)
                .containsExactly("wire_name");
        assertThat(fields.get(0).required()).isTrue();
        assertThat(fields.get(0).constraints()).containsExactly("NotBlank");
    }

    @Test
    void recursiveDtoIsCycleSafe() {
        List<RequestBodyField> fields = DtoFieldExtractor.extractRequestBody(Node.class);

        assertThat(fields).extracting(RequestBodyField::name)
                .containsExactly("label", "child");
        // Self-reference is cut instead of recursing forever.
        assertThat(fields.get(1).fields()).isEmpty();
    }

    @Test
    void inheritedFieldsAreIncluded() {
        assertThat(DtoFieldExtractor.extractRequestBody(Child.class))
                .extracting(RequestBodyField::name)
                .containsExactly("extra", "id");
    }

    /** Holder so generic body types can be read reflectively. */
    static class Bodies {
        List<CreateUser> userList() { return null; }
        java.util.Optional<CreateUser> maybeUser() { return null; }
    }

    @Test
    void collectionAndOptionalBodiesUnwrapToElementFields() throws Exception {
        // Request and response share one extractor, so a List<Dto> or
        // Optional<Dto> body yields the DTO fields just like a response.
        for (String method : List.of("userList", "maybeUser")) {
            var type = Bodies.class.getDeclaredMethod(method).getGenericReturnType();
            assertThat(DtoFieldExtractor.extractRequestBody(type))
                    .extracting(RequestBodyField::name)
                    .containsExactly("name", "age", "address", "tags");
        }
    }

    @Test
    void nonDtoBodiesYieldNoFields() {
        assertThat(DtoFieldExtractor.extractRequestBody(Map.class)).isEmpty();
        assertThat(DtoFieldExtractor.extractRequestBody(String.class)).isEmpty();
        assertThat(DtoFieldExtractor.extractRequestBody(List.class)).isEmpty();
        assertThat(DtoFieldExtractor.extractRequestBody(null)).isEmpty();
    }
}
