package com.apiscope.sample.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Default (no {@code security-demo} profile): permit everything.
 *
 * <p>Adding {@code spring-boot-starter-security} normally locks every
 * endpoint behind a generated password. This explicit permit-all chain —
 * CSRF, form login and HTTP Basic all disabled — keeps the default boot
 * completely unaffected, so the sample app and the APIScope UI behave
 * exactly as they did before. Activate the {@code security-demo} profile
 * to see the secured variant.</p>
 */
@Configuration
@Profile("!security-demo")
@EnableWebSecurity
public class OpenSecurityConfig {

    @Bean
    public SecurityFilterChain openSecurityFilterChain(HttpSecurity http) throws Exception {
        return http
                .csrf(csrf -> csrf.disable())
                .formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable())
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .build();
    }
}
