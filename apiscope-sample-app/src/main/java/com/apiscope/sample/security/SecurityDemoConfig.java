package com.apiscope.sample.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Spring Security demo, OFF by default. Only with
 * {@code --spring.profiles.active=security-demo} (plus the ollama profile
 * if you want APIScope chat) does this configuration exist: HTTP Basic
 * auth, stateless sessions, billing endpoints authenticated, and refunds
 * restricted to ADMIN by {@code @PreAuthorize} on the controller method.
 * Without the profile, {@link OpenSecurityConfig} keeps the app exactly
 * as open as it was before the security starter was added.
 */
@Configuration
@Profile("security-demo")
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityDemoConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        return http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // Liveness stays public, as in real deployments.
                        .requestMatchers("/actuator/health", "/api/v1/billing/ping")
                        .permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/billing/invoices/*/refunds")
                        .hasRole("ADMIN")
                        .requestMatchers("/api/v1/billing/**").authenticated()
                        .anyRequest().permitAll())
                .httpBasic(basic -> {
                })
                .build();
    }

    @Bean
    public UserDetailsService userDetailsService(SecurityDemoProperties properties,
                                                 PasswordEncoder passwordEncoder) {
        return new InMemoryUserDetailsManager(
                User.withUsername(properties.adminUsername())
                        .password(passwordEncoder.encode(properties.adminPassword()))
                        .roles("ADMIN", "USER")
                        .build(),
                User.withUsername(properties.userUsername())
                        .password(passwordEncoder.encode(properties.userPassword()))
                        .roles("USER")
                        .build());
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
