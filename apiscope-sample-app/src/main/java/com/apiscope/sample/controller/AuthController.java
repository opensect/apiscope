package com.apiscope.sample.controller;

import com.apiscope.sample.common.RequestBodies;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Authentication &amp; Authorization API — login, token refresh, OAuth, MFA, and API keys.
 * Demo only: tokens are random opaque values issued by this sample
 * app; they do not authenticate anything outside it.
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    @PostMapping("/login")
    public ResponseEntity<Map<String, Object>> login(@RequestBody(required = false) Map<String, Object> request) {
        request = RequestBodies.orEmpty(request);
        return ResponseEntity.ok(Map.of(
                "accessToken", UUID.randomUUID().toString(),
                "refreshToken", UUID.randomUUID().toString(),
                "expiresIn", 3600,
                "tokenType", "Bearer"
        ));
    }

    @PostMapping("/token/refresh")
    public ResponseEntity<Map<String, Object>> refreshToken(@RequestBody(required = false) Map<String, Object> request) {
        request = RequestBodies.orEmpty(request);
        return ResponseEntity.ok(Map.of(
                "accessToken", UUID.randomUUID().toString(),
                "expiresIn", 3600,
                "tokenType", "Bearer"
        ));
    }

    @PostMapping("/logout")
    public ResponseEntity<Map<String, Object>> logout(@RequestBody(required = false) Map<String, Object> request) {
        request = RequestBodies.orEmpty(request);
        return ResponseEntity.ok(Map.of("loggedOut", true));
    }

    @PostMapping("/password/forgot")
    public ResponseEntity<Map<String, Object>> forgotPassword(@RequestBody(required = false) Map<String, Object> request) {
        request = RequestBodies.orEmpty(request);
        return ResponseEntity.ok(Map.of("message", "Reset link sent", "email", request.getOrDefault("email", "")));
    }

    @PostMapping("/password/reset")
    public ResponseEntity<Map<String, Object>> resetPassword(@RequestBody(required = false) Map<String, Object> request) {
        request = RequestBodies.orEmpty(request);
        return ResponseEntity.ok(Map.of("passwordReset", true));
    }

    @PostMapping("/mfa/enable")
    public ResponseEntity<Map<String, Object>> enableMfa(@RequestBody(required = false) Map<String, Object> request) {
        request = RequestBodies.orEmpty(request);
        return ResponseEntity.ok(Map.of(
                "mfaEnabled", false,
                "pendingVerification", true
        ));
    }

    @PostMapping("/mfa/verify")
    public ResponseEntity<Map<String, Object>> verifyMfa(@RequestBody(required = false) Map<String, Object> request) {
        request = RequestBodies.orEmpty(request);
        return ResponseEntity.ok(Map.of("verified", true, "mfaFullyEnabled", true));
    }

    @PostMapping("/api-keys")
    public ResponseEntity<Map<String, Object>> createApiKey(@RequestBody(required = false) Map<String, Object> request) {
        request = RequestBodies.orEmpty(request);
        return ResponseEntity.status(201).body(Map.of(
                "keyId", UUID.randomUUID().toString(),
                "apiKey", UUID.randomUUID().toString().replace("-", ""),
                "name", request.getOrDefault("name", "My Key"),
                "createdAt", java.time.Instant.now().toString()
        ));
    }

    @GetMapping("/api-keys")
    public ResponseEntity<Map<String, Object>> listApiKeys(
            @RequestParam String userId,
            @RequestParam(defaultValue = "true") boolean active) {
        return ResponseEntity.ok(Map.of("userId", userId, "apiKeys", List.of()));
    }

    @DeleteMapping("/api-keys/{keyId}")
    public ResponseEntity<Map<String, Object>> revokeApiKey(@PathVariable String keyId) {
        return ResponseEntity.ok(Map.of("keyId", keyId, "revoked", true));
    }
}
