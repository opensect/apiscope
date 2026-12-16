package com.apiscope.core.security;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AuthenticatedUserDetectorTest {

    private AuthenticatedUserDetector detector(Object authentication) {
        return new AuthenticatedUserDetector(() -> authentication);
    }

    @Test
    void authenticatedUserCounts() {
        assertThat(detector(FakeAuthentications.loggedInUser())
                .isAuthenticatedUser()).isTrue();
    }

    @Test
    void anonymousPrincipalDoesNotCount() {
        assertThat(detector(FakeAuthentications.anonymousPrincipal())
                .isAuthenticatedUser()).isFalse();
    }

    @Test
    void roleAnonymousAuthorityDoesNotCount() {
        assertThat(detector(FakeAuthentications.anonymousAuthorityOnly())
                .isAuthenticatedUser()).isFalse();
        // Authorities exposed as plain strings are recognised too.
        var stringAuthorities = new FakeAuthentications.FakeAuthentication(
                true, "alice", List.of("ROLE_ANONYMOUS"));
        assertThat(detector(stringAuthorities).isAuthenticatedUser()).isFalse();
    }

    @Test
    void anonymousTokenClassDoesNotCount() {
        var detector = new AuthenticatedUserDetector(
                FakeAuthentications.FakeAnonymousToken::new,
                FakeAuthentications.FakeAnonymousToken.class.getName());
        assertThat(detector.isAuthenticatedUser()).isFalse();
    }

    @Test
    void unauthenticatedAndAbsentDoNotCount() {
        assertThat(detector(FakeAuthentications.unauthenticated())
                .isAuthenticatedUser()).isFalse();
        assertThat(detector(null).isAuthenticatedUser()).isFalse();
        assertThat(detector(new FakeAuthentications.FakeAuthentication(
                true, null, List.of())).isAuthenticatedUser()).isFalse();
    }

    @Test
    void springSecurityAbsentOnClasspathReportsFalse() {
        // No Spring Security in this module's test classpath: the reflective
        // lookup must fail closed, not throw.
        assertThat(AuthenticatedUserDetector.springSecurity()
                .isAuthenticatedUser()).isFalse();
    }

    @Test
    void brokenSupplierOrShapeFailsClosed() {
        var throwing = new AuthenticatedUserDetector(() -> {
            throw new IllegalStateException("boom");
        });
        assertThat(throwing.isAuthenticatedUser()).isFalse();
        assertThat(detector(new Object()).isAuthenticatedUser()).isFalse();
    }
}
