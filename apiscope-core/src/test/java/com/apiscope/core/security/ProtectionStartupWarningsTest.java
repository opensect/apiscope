package com.apiscope.core.security;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ProtectionStartupWarningsTest {

    private ProtectionSettings settings(String token, boolean allowAdmin,
                                        boolean allowAccess) {
        return new ProtectionSettings(token, allowAdmin, allowAccess, List.of());
    }

    @Test
    void defaultProtectedStateStaysSilentWithOrWithoutToken() {
        assertThat(ProtectionStartupWarnings.messages(
                settings(null, false, false))).isEmpty();
        assertThat(ProtectionStartupWarnings.messages(
                settings("token", false, false))).isEmpty();
    }

    @Test
    void remoteAdminOptOutWithoutTokenWarnsNamingOnlyAdminGroup() {
        List<String> warnings = ProtectionStartupWarnings.messages(
                settings(null, true, false));

        assertThat(warnings).hasSize(1);
        assertThat(warnings.get(0))
                .contains("apiscope.security.allow-remote-admin=true")
                .contains(ProtectedEndpoints.REINDEX_PATH)
                .contains(ProtectedEndpoints.MOCK_DATA_PATH)
                .doesNotContain("allow-remote-access");
    }

    @Test
    void remoteAccessOptOutWithoutTokenWarnsNamingOnlyExecuteGroup() {
        List<String> warnings = ProtectionStartupWarnings.messages(
                settings(null, false, true));

        assertThat(warnings).hasSize(1);
        assertThat(warnings.get(0))
                .contains("apiscope.flow.allow-remote-access=true")
                .contains(ProtectedEndpoints.TESTING_EXECUTE_PATH)
                .contains(ProtectedEndpoints.FLOW_EXECUTE_PATH)
                .doesNotContain("allow-remote-admin");
    }

    @Test
    void bothOptOutsWithoutTokenWarnTwice() {
        assertThat(ProtectionStartupWarnings.messages(
                settings(null, true, true))).hasSize(2);
    }

    @Test
    void optOutWithTokenConfiguredStillWarns() {
        // The policy is OR: an opt-out bypasses the token check, so
        // setting a token does not restore protection.
        List<String> warnings = ProtectionStartupWarnings.messages(
                settings("token", true, true));

        assertThat(warnings).hasSize(2);
        assertThat(warnings.get(0)).contains("bypasses the token check")
                .doesNotContain("Set apiscope.admin-token, or");
    }
}
