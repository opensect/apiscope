package com.apiscope.sample;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Plain Spring Boot sample application. Its ONLY APIScope integration is
 * the {@code apiscope-spring-boot-starter} dependency in {@code pom.xml} —
 * no APIScope annotations, imports or required configuration anywhere in
 * this codebase. Remove that one dependency and this is still a fully
 * working Spring Boot app (billing API, service-to-service demo clients,
 * caching, async events, security-demo profile and all).
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class SampleApplication {

    public static void main(String[] args) {
        SpringApplication.run(SampleApplication.class, args);
    }
}
