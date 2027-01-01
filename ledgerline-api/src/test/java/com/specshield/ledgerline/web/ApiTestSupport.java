package com.specshield.ledgerline.web;

import static io.restassured.RestAssured.given;

import com.specshield.ledgerline.MutableClock;
import com.specshield.ledgerline.MutableClockConfig;
import com.specshield.ledgerline.PostgresContainerConfig;
import com.specshield.ledgerline.webhook.MerchantSink;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/** Shared context for API integration tests: real PostgreSQL 17, mutable clock, clean tables per test. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import({PostgresContainerConfig.class, MutableClockConfig.class})
abstract class ApiTestSupport {

    static final String ADMIN_USER = "test-admin";
    static final String ADMIN_PASSWORD = "test-only-admin-password-0001";
    static final String CHECKER_USER = "test-checker";
    static final String CHECKER_PASSWORD = "test-only-checker-password-0001";
    static final String VIEWER_USER = "test-viewer";
    static final String VIEWER_PASSWORD = "test-only-viewer-password-0001";

    static final String ORDER_JSON = """
            {"merchantRef":"synthetic-order-1001","amountMinor":2599,"currency":"USD"}""";

    @LocalServerPort
    int port;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MutableClock clock;

    @Autowired
    FailureInjectionHook failureHook;

    @Autowired
    MerchantSink merchantSink;

    @Autowired
    RateLimiter rateLimiter;

    @BeforeEach
    void resetState() {
        RestAssured.port = port;
        clock.reset();
        TestOnlyFailureController.reset();
        failureHook.disarm();
        merchantSink.reset();
        rateLimiter.reset();
        // Not shedlock: ShedLock remembers which lock rows it has inserted and afterwards only updates them.
        jdbc.execute(
                "TRUNCATE orders, order_events_inbox, audit_log, idempotency_keys, outbox, mockpay_ledger, journal_entries, journal_lines, settlement_files, settlement_payouts, settlement_lines, bank_statements, bank_statement_lines, recon_runs, recon_matches, recon_breaks, recon_break_events RESTART IDENTITY");
    }

    static Response postJson(String path, String key, String body) {
        var spec = given().contentType(ContentType.JSON).body(body);
        if (key != null) {
            spec = spec.header(IdempotencyFilter.HEADER, key);
        }
        return spec.when().post(path);
    }

    static Response post(String path, String key) {
        var spec = given();
        if (key != null) {
            spec = spec.header(IdempotencyFilter.HEADER, key);
        }
        return spec.when().post(path);
    }

    static String createOrder(String key) {
        return postJson("/api/v1/orders", key, ORDER_JSON)
                .then()
                .statusCode(201)
                .extract()
                .path("id");
    }

    static RequestSpecification asAdmin() {
        return given().auth().preemptive().basic(ADMIN_USER, ADMIN_PASSWORD);
    }

    /** The second ADMIN, who approves what the first proposes. */
    static RequestSpecification asChecker() {
        return given().auth().preemptive().basic(CHECKER_USER, CHECKER_PASSWORD);
    }

    static RequestSpecification asViewer() {
        return given().auth().preemptive().basic(VIEWER_USER, VIEWER_PASSWORD);
    }

    long count(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Long.class);
    }
}
