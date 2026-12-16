package com.apiscope.core.testing;

import com.apiscope.core.scanner.ApiEndpointMetadata;
import com.apiscope.core.scanner.ApiEndpointMetadata.RequestBodyField;

import java.util.List;

/** Shared endpoint fixtures for mock-data tests. */
final class MockDataTestSupport {

    private MockDataTestSupport() {}

    static ApiEndpointMetadata createUserEndpoint() {
        return new ApiEndpointMetadata(
                "/api/users/{id}", "POST", "UserController", "com.example.user",
                "createUser", "Create a user",
                List.of("id"), List.of("notify"), List.of("source"),
                "CreateUserRequest",
                List.of(
                        new RequestBodyField("name", "String"),
                        new RequestBodyField("email", "String"),
                        new RequestBodyField("age", "int"),
                        new RequestBodyField("password", "String"),
                        new RequestBodyField("address", "Address", List.of(
                                new RequestBodyField("city", "String"),
                                new RequestBodyField("zipCode", "String"))),
                        new RequestBodyField("tags", "List<String>")),
                "UserResponse");
    }

    static ApiEndpointMetadata getUserEndpoint() {
        return new ApiEndpointMetadata(
                "/api/users/{id}", "GET", "UserController", "getUser", "Get a user",
                List.of("id"), List.of(), List.of(), null, "UserResponse");
    }
}
