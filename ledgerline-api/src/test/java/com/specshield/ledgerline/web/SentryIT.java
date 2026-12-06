package com.specshield.ledgerline.web;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import io.sentry.Sentry;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Sentry turned on against a local stand-in for sentry.io: a failing request produces an event tagged with the
 * environment and release, carrying none of the request's credentials, cookies or client address.
 */
class SentryIT extends ApiTestSupport {

    static final WireMockServer sentry =
            new WireMockServer(WireMockConfiguration.options().dynamicPort());

    static {
        sentry.start();
        sentry.stubFor(WireMock.post(WireMock.urlPathMatching("/api/1/envelope/"))
                .willReturn(WireMock.aResponse().withStatus(200).withBody("{}")));
    }

    @DynamicPropertySource
    static void sentryProperties(DynamicPropertyRegistry registry) {
        registry.add("sentry.dsn", () -> "http://public-key@localhost:" + sentry.port() + "/1");
        registry.add("sentry.environment", () -> "integration-test");
        registry.add("sentry.release", () -> "0123456789abcdef");
        registry.add("ledgerline.browser-monitoring.sentry-dsn", () -> "https://browser-key@o1.ingest.example/2");
    }

    @AfterAll
    static void stop() {
        Sentry.close();
        sentry.stop();
    }

    @Test
    @DisplayName("a 500 is reported with environment and release, without Authorization, cookies or client IP")
    void reportsWithoutPersonalData() {
        String authorization = "Basic "
                + Base64.getEncoder()
                        .encodeToString((ADMIN_USER + ":" + ADMIN_PASSWORD).getBytes(StandardCharsets.UTF_8));

        given().header("Authorization", authorization)
                .header("Cookie", "session=cookie-value-must-not-leak")
                .header("X-Forwarded-For", "203.0.113.77")
                .header("Idempotency-Key", "key-sentry-0001")
                .post(TestOnlyFailureController.PATH)
                .then()
                .statusCode(500);

        Sentry.flush(5_000);
        String events = await().atMost(Duration.ofSeconds(15))
                .until(SentryIT::envelopes, body -> body.contains("synthetic failure for tests"));

        assertThat(events)
                .contains("\"environment\":\"integration-test\"")
                .contains("\"release\":\"0123456789abcdef\"")
                .doesNotContain(authorization.substring("Basic ".length()))
                .doesNotContain(ADMIN_PASSWORD)
                .doesNotContain("cookie-value-must-not-leak")
                .doesNotContain("203.0.113.77")
                .doesNotContain("{{auto}}");
    }

    @Test
    @DisplayName("GET /api/v1/meta hands the browser DSN to the console, and the CSP allows its host")
    void browserSettings() {
        var meta = given().get("/api/v1/meta").then().statusCode(200);
        meta.body("sentry.dsn", org.hamcrest.Matchers.equalTo("https://browser-key@o1.ingest.example/2"))
                .body("sentry.environment", org.hamcrest.Matchers.equalTo("local"))
                .header(
                        "Content-Security-Policy",
                        org.hamcrest.Matchers.containsString("connect-src 'self' https://o1.ingest.example;"));
    }

    private static String envelopes() {
        List<LoggedRequest> requests =
                sentry.findAll(WireMock.postRequestedFor(WireMock.urlPathMatching("/api/1/envelope/")));
        StringBuilder all = new StringBuilder();
        for (LoggedRequest request : requests) {
            all.append(decode(request.getBody())).append('\n');
        }
        return all.toString();
    }

    private static String decode(byte[] body) {
        if (body.length > 1 && (body[0] & 0xff) == 0x1f && (body[1] & 0xff) == 0x8b) {
            try (var in = new GZIPInputStream(new ByteArrayInputStream(body))) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return new String(body, StandardCharsets.UTF_8);
    }
}
