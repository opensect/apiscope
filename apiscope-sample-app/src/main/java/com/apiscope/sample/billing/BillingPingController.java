package com.apiscope.sample.billing;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;

/**
 * Liveness ping for the downstream billing area — used by the downstream
 * health indicator. Kept separate from Actuator health so checking the
 * downstream never recurses into checking <em>its</em> downstream.
 */
@RestController
@RequestMapping("/api/v1/billing")
public class BillingPingController {

    private final String serviceName;

    public BillingPingController(
            @Value("${spring.application.name:sample-app}") String serviceName) {
        this.serviceName = serviceName;
    }

    @GetMapping("/ping")
    public Map<String, Object> ping() {
        return Map.of(
                "status", "UP",
                "service", serviceName,
                "timestamp", Instant.now().toString());
    }
}
