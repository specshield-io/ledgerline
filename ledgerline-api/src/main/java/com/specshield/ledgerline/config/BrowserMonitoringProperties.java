package com.specshield.ledgerline.config;

import java.net.URI;
import java.util.Optional;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Sentry for the operations console. {@code GET /api/v1/meta} hands these to the browser, and the Content-Security-Policy
 * allows the DSN's host in {@code connect-src}. A browser DSN is public by design: it can only submit events.
 *
 * @param sentryDsn DSN of the console's Sentry project; blank turns browser error reporting off
 * @param environment Sentry environment tag, for example {@code production}
 * @param release Sentry release: the git SHA of the image
 */
@ConfigurationProperties("ledgerline.browser-monitoring")
public record BrowserMonitoringProperties(String sentryDsn, String environment, String release) {

    public BrowserMonitoringProperties {
        sentryDsn = sentryDsn == null || sentryDsn.isBlank() ? null : sentryDsn.strip();
        environment = environment == null || environment.isBlank() ? "local" : environment;
        release = release == null || release.isBlank() ? "unknown" : release;
        if (sentryDsn != null) {
            origin(sentryDsn); // fail at startup, not in the browser
        }
    }

    public boolean enabled() {
        return sentryDsn != null;
    }

    /** {@code https://host[:port]} the browser sends events to, when enabled. */
    public Optional<String> sentryOrigin() {
        return Optional.ofNullable(sentryDsn).map(BrowserMonitoringProperties::origin);
    }

    private static String origin(String dsn) {
        URI uri;
        try {
            uri = URI.create(dsn);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("ledgerline.browser-monitoring.sentry-dsn is not a URL");
        }
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() == null) {
            // Never echo the value.
            throw new IllegalArgumentException(
                    "ledgerline.browser-monitoring.sentry-dsn must look like https://<key>@<host>/<project>");
        }
        return "https://" + uri.getHost() + (uri.getPort() == -1 ? "" : ":" + uri.getPort());
    }
}
