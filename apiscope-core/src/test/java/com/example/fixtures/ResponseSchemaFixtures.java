package com.example.fixtures;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Response-schema fixtures: one handler per return-type shape the scanner
 * must document. Outside {@code com.apiscope.*} like the other host-app
 * fixtures, so the scanner treats them as host endpoints.
 */
public final class ResponseSchemaFixtures {

    private ResponseSchemaFixtures() {}

    public record AddressView(String city) {}

    public record UserView(@NotBlank @JsonProperty("user_name") String name,
                           AddressView address) {}

    public static class ApiResponse<T> {
        public boolean success;
        public T data;
    }

    /** Stand-in for Spring Data's Page (no compile dependency in core). */
    public interface Page<T> {}

    @RestController
    @RequestMapping("/api/response-schema")
    public static class ResponseSchemaController {

        @GetMapping("/user")
        public ResponseEntity<UserView> user() {
            return null;
        }

        @GetMapping("/users")
        public List<UserView> users() {
            return null;
        }

        @GetMapping("/page")
        public Page<UserView> page() {
            return null;
        }

        @GetMapping("/wrapped")
        public ApiResponse<UserView> wrapped() {
            return null;
        }

        @GetMapping("/map")
        public Map<String, Object> map() {
            return null;
        }

        @GetMapping("/none")
        public void none() {}
    }
}
