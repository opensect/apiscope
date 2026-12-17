package com.apiscope.sample;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Plain Spring Boot sample application. The sample <em>code</em> is
 * independent of APIScope: no APIScope annotations, imports or API calls
 * anywhere in this codebase, so the billing API, demo clients, caching,
 * async events and security-demo profile all work without it. The build
 * and configuration are not quite as clean, and that is deliberate demo
 * wiring: {@code pom.xml} carries the starter (plus the Ollama client
 * library APIScope chat uses), inherits the APIScope parent POM, and
 * {@code application.properties} sets {@code apiscope.*} options and an
 * {@code ollama} profile. Remove the starter dependency and those
 * properties and this is still a fully working Spring Boot app — which
 * is the point: APIScope observes a real host from the outside.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class SampleApplication {

    public static void main(String[] args) {
        SpringApplication.run(SampleApplication.class, args);
    }
}
