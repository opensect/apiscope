package com.apiscope.core.scanner;

import com.apiscope.core.scanner.ApiEndpointMetadata.RequestBodyField;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Response-schema extraction: transparent unwrapping
 * (ResponseEntity/Optional/Page/Slice/collections/arrays), generic wrapper
 * DTOs with the type variable resolved, and the no-fields cases
 * (Map/void/String/primitives/enums) that must never invent a schema.
 */
class ResponseFieldExtractorTest {

    record Address(@NotBlank String city, String zipCode) {}

    enum Status { ACTIVE, SUSPENDED }

    record UserDto(@NotBlank @JsonProperty("user_name") String name,
                   @JsonIgnore String secret,
                   Address address, Status status, List<String> tags) {}

    record Summary(long total, UserDto owner) {}

    static class ApiResponse<T> {
        boolean success;
        T data;
        String message;
    }

    /** Stand-ins for Spring Data paging types (no compile dependency). */
    interface Page<T> {}

    interface Slice<T> {}

    static class GenericPage<T> implements Page<T> {}

    static class UserList extends ArrayList<UserDto> {}

    record PageView<T>(List<T> content, long totalElements) {}

    static class Envelope {
        ApiResponse<UserDto> result;
        List<ApiResponse<Address>> history;
    }

    static class Base<T> {
        T payload;
    }

    static class Child extends Base<UserDto> {
        String extra;
    }

    static class TreeNode {
        String label;
        TreeNode child;
        List<TreeNode> children;
    }

    record RecursiveWrapper<T>(T value, RecursiveWrapper<T> next) {}

    static class Identified {
        @JsonProperty(value = "id", required = true)
        Long id;
        String label;
    }

    static class Level1 { String name; Level2 next; }
    static class Level2 { String name; Level3 next; }
    static class Level3 { String name; Level4 next; }
    static class Level4 { String name; }

    static class Wide {
        String f01;
        String f02;
        String f03;
        String f04;
        String f05;
        String f06;
        String f07;
        String f08;
        String f09;
        String f10;
        String f11;
        String f12;
        String f13;
        String f14;
        String f15;
        String f16;
        String f17;
        String f18;
        String f19;
        String f20;
        String f21;
        String f22;
        String f23;
        String f24;
        String f25;
        String f26;
        String f27;
        String f28;
        String f29;
        String f30;
        String f31;
        String f32;
        String f33;
        String f34;
        String f35;
        String f36;
        String f37;
        String f38;
        String f39;
        String f40;
        String f41;
        String f42;
        String f43;
        String f44;
        String f45;
        String f46;
        String f47;
        String f48;
        String f49;
        String f50;
        String f51;
        String f52;
        String f53;
        String f54;
        String f55;
    }

    /** Holder so generic return types can be read reflectively. */
    @SuppressWarnings("rawtypes")
    static class Responses {
        ResponseEntity<UserDto> entity() { return null; }
        HttpEntity<UserDto> httpEntity() { return null; }
        Page<UserDto> page() { return null; }
        Slice<UserDto> slice() { return null; }
        GenericPage<UserDto> genericPage() { return null; }
        ResponseEntity<Page<UserDto>> entityPage() { return null; }
        List<UserDto> list() { return null; }
        List<List<UserDto>> nestedList() { return null; }
        UserList userList() { return null; }
        UserDto[] array() { return null; }
        Optional<UserDto> optional() { return null; }
        ResponseEntity<? extends UserDto> wildcardEntity() { return null; }
        List<? extends UserDto> wildcardList() { return null; }
        ApiResponse<UserDto> wrapped() { return null; }
        ApiResponse<List<UserDto>> wrappedList() { return null; }
        ApiResponse<String> wrappedText() { return null; }
        PageView<UserDto> pageView() { return null; }
        Envelope envelope() { return null; }
        Child child() { return null; }
        Summary summary() { return null; }
        TreeNode tree() { return null; }
        RecursiveWrapper<UserDto> recursiveWrapper() { return null; }
        Identified identified() { return null; }
        Level1 chain() { return null; }
        Wide wide() { return null; }
        Map<String, Object> map() { return null; }
        Map<String, UserDto> mapOfDto() { return null; }
        String text() { return null; }
        int count() { return 0; }
        Boolean flag() { return null; }
        Status status() { return null; }
        void nothing() {}
        ResponseEntity<String> entityText() { return null; }
        ResponseEntity<Void> entityVoid() { return null; }
        List<String> textList() { return null; }
        List rawList() { return null; }
        ResponseEntity rawEntity() { return null; }
        ResponseEntity<?> wildcardUnknown() { return null; }
    }

    private List<RequestBodyField> response(String method) throws Exception {
        return DtoFieldExtractor.extractResponse(
                Responses.class.getDeclaredMethod(method).getGenericReturnType());
    }

    private static List<String> names(List<RequestBodyField> fields) {
        return fields.stream().map(RequestBodyField::name).toList();
    }

    private static RequestBodyField field(List<RequestBodyField> fields, String name) {
        return fields.stream().filter(f -> f.name().equals(name)).findFirst().orElseThrow();
    }

    private static void assertUserFields(List<RequestBodyField> fields) {
        assertThat(names(fields)).containsExactly("user_name", "address", "status", "tags");
    }

    @Test
    void responseEntityDtoFieldsHonourJacksonAndConstraints() throws Exception {
        List<RequestBodyField> fields = response("entity");

        assertUserFields(fields);
        RequestBodyField name = field(fields, "user_name");
        assertThat(name.type()).isEqualTo("String");
        assertThat(name.required()).isTrue();
        assertThat(name.constraints()).containsExactly("NotBlank");

        RequestBodyField address = field(fields, "address");
        assertThat(address.type()).isEqualTo("Address");
        assertThat(names(address.fields())).containsExactly("city", "zipCode");
        assertThat(field(address.fields(), "city").required()).isTrue();

        // Enum and scalar-collection fields are typed but not expanded.
        assertThat(field(fields, "status").type()).isEqualTo("Status");
        assertThat(field(fields, "status").fields()).isEmpty();
        assertThat(field(fields, "tags").type()).isEqualTo("List<String>");
        assertThat(field(fields, "tags").fields()).isEmpty();
    }

    @Test
    void transparentWrappersUnwrapToElementFields() throws Exception {
        for (String method : List.of("httpEntity", "page", "slice", "genericPage",
                "entityPage", "list", "nestedList", "userList", "array", "optional",
                "wildcardEntity", "wildcardList")) {
            assertUserFields(response(method));
        }
    }

    @Test
    void genericWrapperResolvesTypeVariable() throws Exception {
        List<RequestBodyField> fields = response("wrapped");

        assertThat(names(fields)).containsExactly("success", "data", "message");
        RequestBodyField data = field(fields, "data");
        assertThat(data.type()).isEqualTo("UserDto");
        assertUserFields(data.fields());

        RequestBodyField listData = field(response("wrappedList"), "data");
        assertThat(listData.type()).isEqualTo("List<UserDto>");
        assertUserFields(listData.fields());

        // Same wrapper, different argument: no cache cross-talk, and a
        // scalar payload stays unexpanded.
        RequestBodyField textData = field(response("wrappedText"), "data");
        assertThat(textData.type()).isEqualTo("String");
        assertThat(textData.fields()).isEmpty();
    }

    @Test
    void pageShapedRecordWrapperKeepsItsOwnFields() throws Exception {
        List<RequestBodyField> fields = response("pageView");

        assertThat(names(fields)).containsExactly("content", "totalElements");
        assertThat(field(fields, "content").type()).isEqualTo("List<UserDto>");
        assertUserFields(field(fields, "content").fields());
    }

    @Test
    void nestedGenericFieldsResolve() throws Exception {
        List<RequestBodyField> fields = response("envelope");

        RequestBodyField result = field(fields, "result");
        assertThat(result.type()).isEqualTo("ApiResponse<UserDto>");
        assertThat(names(result.fields())).containsExactly("success", "data", "message");
        assertThat(field(result.fields(), "data").type()).isEqualTo("UserDto");
        assertUserFields(field(result.fields(), "data").fields());

        RequestBodyField history = field(fields, "history");
        assertThat(history.type()).isEqualTo("List<ApiResponse<Address>>");
        RequestBodyField historyData = field(history.fields(), "data");
        assertThat(historyData.type()).isEqualTo("Address");
        assertThat(names(historyData.fields())).containsExactly("city", "zipCode");
    }

    @Test
    void genericSuperclassFieldResolves() throws Exception {
        List<RequestBodyField> fields = response("child");

        assertThat(names(fields)).containsExactly("extra", "payload");
        assertThat(field(fields, "payload").type()).isEqualTo("UserDto");
        assertUserFields(field(fields, "payload").fields());
    }

    @Test
    void recordResponseExpandsNestedDto() throws Exception {
        List<RequestBodyField> fields = response("summary");

        assertThat(names(fields)).containsExactly("total", "owner");
        assertThat(field(fields, "total").type()).isEqualTo("long");
        assertUserFields(field(fields, "owner").fields());
    }

    @Test
    void recursiveDtosAreCycleSafe() throws Exception {
        List<RequestBodyField> tree = response("tree");
        assertThat(names(tree)).containsExactly("label", "child", "children");
        assertThat(field(tree, "child").fields()).isEmpty();
        assertThat(field(tree, "children").type()).isEqualTo("List<TreeNode>");
        assertThat(field(tree, "children").fields()).isEmpty();

        List<RequestBodyField> wrapper = response("recursiveWrapper");
        assertThat(names(wrapper)).containsExactly("value", "next");
        assertUserFields(field(wrapper, "value").fields());
        assertThat(field(wrapper, "next").type()).isEqualTo("RecursiveWrapper<UserDto>");
        assertThat(field(wrapper, "next").fields()).isEmpty();
    }

    @Test
    void jsonPropertyRequiredFlagIsHonoured() throws Exception {
        RequestBodyField id = field(response("identified"), "id");

        assertThat(id.required()).isTrue();
        assertThat(id.constraints()).isEmpty();
    }

    @Test
    void nestingIsDepthLimited() throws Exception {
        List<RequestBodyField> fields = response("chain");

        RequestBodyField level2 = field(fields, "next");
        assertThat(names(level2.fields())).containsExactly("name", "next");
        RequestBodyField level3 = field(level2.fields(), "next");
        assertThat(names(level3.fields())).containsExactly("name", "next");
        // Third level is listed but not expanded further.
        RequestBodyField level4 = field(level3.fields(), "next");
        assertThat(level4.type()).isEqualTo("Level4");
        assertThat(level4.fields()).isEmpty();
    }

    @Test
    void fieldCountPerLevelIsCapped() throws Exception {
        assertThat(response("wide")).hasSize(DtoFieldExtractor.MAX_FIELDS_PER_LEVEL);
    }

    @Test
    void mapsAndScalarsYieldNoFields() throws Exception {
        for (String method : List.of("map", "mapOfDto", "text", "count", "flag",
                "status", "nothing", "entityText", "entityVoid", "textList",
                "rawList", "rawEntity", "wildcardUnknown")) {
            assertThat(response(method)).as(method).isEmpty();
        }
        assertThat(DtoFieldExtractor.extractResponse(null)).isEmpty();
    }
}
