package com.apiscope.sample.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Authentication &amp; Authorization API — login, token refresh, OAuth, MFA, and API keys.
 * Demo only: every token/secret returned here is an obvious placeholder.
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    @PostMapping("/login")
    public ResponseEntity<Map<String, Object>> login(@RequestBody Map<String, Object> request) {
        return ResponseEntity.ok(Map.of(
                "accessToken", "demo-access-token-not-a-real-jwt",
                "refreshToken", UUID.randomUUID().toString(),
                "expiresIn", 3600,
                "tokenType", "Bearer"
        ));
    }

    @PostMapping("/token/refresh")
    public ResponseEntity<Map<String, Object>> refreshToken(@RequestBody Map<String, Object> request) {
        return ResponseEntity.ok(Map.of(
                "accessToken", "demo-access-token-not-a-real-jwt",
                "expiresIn", 3600,
                "tokenType", "Bearer"
        ));
    }

    @PostMapping("/logout")
    public ResponseEntity<Map<String, Object>> logout(@RequestBody Map<String, Object> request) {
        return ResponseEntity.ok(Map.of("loggedOut", true));
    }

    @PostMapping("/password/forgot")
    public ResponseEntity<Map<String, Object>> forgotPassword(@RequestBody Map<String, Object> request) {
        return ResponseEntity.ok(Map.of("message", "Reset link sent", "email", request.getOrDefault("email", "")));
    }

    @PostMapping("/password/reset")
    public ResponseEntity<Map<String, Object>> resetPassword(@RequestBody Map<String, Object> request) {
        return ResponseEntity.ok(Map.of("passwordReset", true));
    }

    @PostMapping("/mfa/enable")
    public ResponseEntity<Map<String, Object>> enableMfa(@RequestBody Map<String, Object> request) {
        return ResponseEntity.ok(Map.of(
                "mfaEnabled", false,
                "pendingVerification", true,
                "qrCodeUrl", "otpauth://totp/APIScope?secret=DEMOONLYNOTAREALSECRET",
                "secret", "DEMO-ONLY-NOT-A-REAL-SECRET"
        ));
    }

    @PostMapping("/mfa/verify")
    public ResponseEntity<Map<String, Object>> verifyMfa(@RequestBody Map<String, Object> request) {
        return ResponseEntity.ok(Map.of("verified", true, "mfaFullyEnabled", true));
    }

    @PostMapping("/api-keys")
    public ResponseEntity<Map<String, Object>> createApiKey(@RequestBody Map<String, Object> request) {
        return ResponseEntity.status(201).body(Map.of(
                "keyId", UUID.randomUUID().toString(),
                "apiKey", "demo-api-key-" + UUID.randomUUID().toString().replace("-", ""),
                "name", request.getOrDefault("name", "My Key"),
                "createdAt", "2026-04-29T00:00:00Z"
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
