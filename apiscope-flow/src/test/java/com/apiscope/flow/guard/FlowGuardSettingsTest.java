package com.apiscope.flow.guard;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

class FlowGuardSettingsTest {

    @Test
    void defaultsAreProtected() {
        FlowGuardSettings settings =
                FlowGuardSettings.fromEnvironment(new MockEnvironment());

        assertThat(settings.allowRemoteAccess()).isFalse();
        assertThat(settings.adminToken()).isNull();
        assertThat(settings.trustedProxies()).isEmpty();
        assertThat(FlowGuardSettings.fromEnvironment(null))
                .isEqualTo(FlowGuardSettings.defaults());
    }

    @Test
    void readsOptOutTokenAndCommaSeparatedTrustedProxies() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("apiscope.flow.allow-remote-access", "true")
                .withProperty("apiscope.admin-token", "s3cret")
                .withProperty("apiscope.rate-limit.trusted-proxies",
                        "10.0.0.1,10.0.0.2");

        FlowGuardSettings settings = FlowGuardSettings.fromEnvironment(environment);

        assertThat(settings.allowRemoteAccess()).isTrue();
        assertThat(settings.adminToken()).isEqualTo("s3cret");
        assertThat(settings.trustedProxies()).containsExactly("10.0.0.1", "10.0.0.2");
        assertThat(settings.toString()).doesNotContain("s3cret");
    }

    @Test
    void readsIndexedTrustedProxiesAsFromYamlList() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("apiscope.rate-limit.trusted-proxies[0]", "10.0.0.1")
                .withProperty("apiscope.rate-limit.trusted-proxies[1]", "10.0.0.2");

        assertThat(FlowGuardSettings.fromEnvironment(environment).trustedProxies())
                .containsExactly("10.0.0.1", "10.0.0.2");
    }
}
