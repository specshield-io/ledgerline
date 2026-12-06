package com.specshield.ledgerline.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class BrowserMonitoringPropertiesTest {

    @Test
    @DisplayName("no DSN: browser reporting is off and the CSP is the default")
    void off() {
        var props = new BrowserMonitoringProperties(" ", null, null);

        assertThat(props.enabled()).isFalse();
        assertThat(props.environment()).isEqualTo("local");
        assertThat(props.release()).isEqualTo("unknown");
        assertThat(SecurityConfig.contentSecurityPolicy(props)).isEqualTo(SecurityConfig.CONTENT_SECURITY_POLICY);
    }

    @Test
    @DisplayName("a DSN adds only its origin to connect-src")
    void on() {
        var props = new BrowserMonitoringProperties(
                "https://abc123@o450.ingest.us.sentry.io/4507", "production", "deadbeef");

        assertThat(props.sentryOrigin()).contains("https://o450.ingest.us.sentry.io");
        assertThat(SecurityConfig.contentSecurityPolicy(props))
                .contains("connect-src 'self' https://o450.ingest.us.sentry.io;")
                .doesNotContain("abc123")
                .contains("script-src 'self';");
    }

    @Test
    @DisplayName("a DSN that is not https://key@host/project fails at startup without echoing it")
    void invalid() {
        assertThatThrownBy(() -> new BrowserMonitoringProperties("http://key@host/1", null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageNotContaining("key@host");
        assertThatThrownBy(() -> new BrowserMonitoringProperties("https://host/1", null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BrowserMonitoringProperties("not a url", null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageNotContaining("not a url");
    }
}
