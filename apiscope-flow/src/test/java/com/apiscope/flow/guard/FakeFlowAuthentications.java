package com.apiscope.flow.guard;

import java.util.List;

/**
 * Fake Spring Security authentication fixtures for the reflective detector:
 * same method shapes, no Spring Security dependency in tests.
 */
final class FakeFlowAuthentications {

    private FakeFlowAuthentications() {
    }

    public static class FakeAuthority {
        private final String authority;

        public FakeAuthority(String authority) {
            this.authority = authority;
        }

        public String getAuthority() {
            return authority;
        }
    }

    public static class FakeAuthentication {
        private final boolean authenticated;
        private final Object principal;
        private final List<Object> authorities;

        public FakeAuthentication(boolean authenticated, Object principal,
                                  List<Object> authorities) {
            this.authenticated = authenticated;
            this.principal = principal;
            this.authorities = authorities;
        }

        public boolean isAuthenticated() {
            return authenticated;
        }

        public Object getPrincipal() {
            return principal;
        }

        public List<Object> getAuthorities() {
            return authorities;
        }
    }

    /** Stands in for AnonymousAuthenticationToken via the class-name seam. */
    public static class FakeAnonymousToken extends FakeAuthentication {
        public FakeAnonymousToken() {
            super(true, "anonymousUser",
                    List.of(new FakeAuthority("ROLE_ANONYMOUS")));
        }
    }

    static FakeAuthentication loggedInUser() {
        return new FakeAuthentication(true, "alice",
                List.of(new FakeAuthority("ROLE_USER")));
    }

    static FakeAuthentication anonymousPrincipal() {
        return new FakeAuthentication(true, "anonymousUser",
                List.of(new FakeAuthority("ROLE_ANONYMOUS")));
    }

    static FakeAuthentication unauthenticated() {
        return new FakeAuthentication(false, "alice",
                List.of(new FakeAuthority("ROLE_USER")));
    }
}
