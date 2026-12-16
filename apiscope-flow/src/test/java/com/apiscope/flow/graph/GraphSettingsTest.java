package com.apiscope.flow.graph;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

class GraphSettingsTest {

    @Test
    void defaultsWhenNothingIsConfigured() {
        GraphSettings settings = GraphSettings.fromEnvironment(new MockEnvironment());

        assertThat(settings.enabled()).isTrue();
        assertThat(settings.topologyWindowMinutes()).isEqualTo(60);
        assertThat(settings.topologyWindowOptionsMinutes())
                .containsExactly(5, 15, 60, 360);
        assertThat(settings.refreshSeconds()).isEqualTo(5);
        assertThat(settings.maxNodes()).isEqualTo(200);
        assertThat(settings.recentTracesLimit()).isEqualTo(20);
        assertThat(GraphSettings.fromEnvironment(null))
                .isEqualTo(GraphSettings.defaults());
    }

    @Test
    void bindsConfiguredValuesIncludingCommaSeparatedOptions() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("apiscope.graph.enabled", "false")
                .withProperty("apiscope.graph.topology-window-minutes", "30")
                .withProperty("apiscope.graph.topology-window-options-minutes",
                        "30,5,30,-1")
                .withProperty("apiscope.graph.refresh-seconds", "10")
                .withProperty("apiscope.graph.max-nodes", "50")
                .withProperty("apiscope.graph.recent-traces-limit", "7");

        GraphSettings settings = GraphSettings.fromEnvironment(environment);

        assertThat(settings.enabled()).isFalse();
        assertThat(settings.topologyWindowMinutes()).isEqualTo(30);
        assertThat(settings.topologyWindowOptionsMinutes()).containsExactly(5, 30);
        assertThat(settings.refreshSeconds()).isEqualTo(10);
        assertThat(settings.maxNodes()).isEqualTo(50);
        assertThat(settings.recentTracesLimit()).isEqualTo(7);
    }

    @Test
    void outOfRangeValuesClampAndZeroMeansDefault() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("apiscope.graph.topology-window-minutes", "99999")
                .withProperty("apiscope.graph.refresh-seconds", "0")
                .withProperty("apiscope.graph.max-nodes", "3")
                .withProperty("apiscope.graph.recent-traces-limit", "500");

        GraphSettings settings = GraphSettings.fromEnvironment(environment);

        assertThat(settings.topologyWindowMinutes()).isEqualTo(10080);
        assertThat(settings.refreshSeconds()).isEqualTo(5);
        assertThat(settings.maxNodes()).isEqualTo(10);
        assertThat(settings.recentTracesLimit()).isEqualTo(200);
        assertThat(settings.clampWindowMinutes(null)).isEqualTo(10080);
        assertThat(settings.clampWindowMinutes(0)).isEqualTo(1);
    }

    @Test
    void malformedValuesFallBackToDefaultsInsteadOfFailing() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("apiscope.graph.enabled", "banana")
                .withProperty("apiscope.graph.max-nodes", "lots");

        GraphSettings settings = GraphSettings.fromEnvironment(environment);

        assertThat(settings.enabled()).isTrue();
        assertThat(settings.maxNodes()).isEqualTo(200);
    }
}
