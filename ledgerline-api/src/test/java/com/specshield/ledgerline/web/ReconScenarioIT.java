package com.specshield.ledgerline.web;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * The 13 reconciliation scenarios end to end over the public API: seeded, generated, ingested, matched and proven.
 * Every scenario leaves I7 to I9 with nothing unexplained and opens no L3 break. Synthetic data only.
 */
@TestPropertySource(properties = "ledgerline.recon.enabled=true")
class ReconScenarioIT extends ApiTestSupport {

    record Run(String id, String account) {}

    private static Response post(String path) {
        return given().header(IdempotencyFilter.HEADER, "key-recon-" + UUID.randomUUID())
                .post(path);
    }

    private static JsonPath get(String path) {
        return given().get(path).then().statusCode(200).extract().jsonPath();
    }

    /** Starts the scenario and waits until its run completes. */
    private static Run start(String slug, String query) {
        Response started = post("/api/v1/recon/scenarios/" + slug + query);
        started.then().statusCode(202);
        String id = started.path("runId");
        assertThat(started.header("Location")).isEqualTo("/api/v1/recon/runs/" + id);
        assertThat(started.<String>path("scenario")).isEqualTo(slug);
        assertThat(started.<String>path("status")).isEqualTo("RUNNING");
        String account = started.path("processorAccountId");
        assertThat(account).matches("mp_acct_[0-9a-f]{8}");
        await().atMost(Duration.ofSeconds(60))
                .pollInterval(Duration.ofMillis(100))
                .until(() -> !"RUNNING".equals(get("/api/v1/recon/runs/" + id).getString("status")));
        JsonPath run = get("/api/v1/recon/runs/" + id);
        assertThat(run.getString("status"))
                .as("failure detail: %s", run.getString("failureDetail"))
                .isEqualTo("COMPLETED");
        return new Run(id, account);
    }

    private static Run start(String slug) {
        return start(slug, "");
    }

    private static List<Map<String, Object>> breaks(Run run) {
        return get("/api/v1/recon/runs/" + run.id() + "/breaks").getList("$");
    }

    private static Map<String, Integer> counts(Run run) {
        Map<String, Integer> counts = new TreeMap<>();
        for (Map<String, Object> b : breaks(run)) {
            counts.merge((String) b.get("breakType"), 1, Integer::sum);
        }
        return counts;
    }

    /** Nothing unexplained on the clearing accounts and no L3 break: every difference is a typed break. */
    private static void balanced(Run run) {
        JsonPath detail = get("/api/v1/recon/runs/" + run.id());
        assertThat(detail.getLong("stats.unexplainedProcessorMinor")).isZero();
        assertThat(detail.getLong("stats.unexplainedInTransitMinor")).isZero();
        assertThat(detail.getLong("stats.unexplainedCashMinor")).isZero();
        assertThat(detail.getLong("stats.invariantsFailed")).isZero();
        assertThat(breaks(run)).extracting(b -> b.get("layer")).doesNotContain("L3");
        JsonPath invariants = get("/api/v1/ledger/invariants?processorAccountId=" + run.account());
        for (String code : List.of("I7", "I8", "I9")) {
            assertThat(invariants.getString("results.find { it.code == '" + code + "' }.status"))
                    .as(code)
                    .isEqualTo("PASS");
        }
    }

    private void assertScenario(String slug, Map<String, Integer> expected) {
        Run run = start(slug);
        assertThat(counts(run)).isEqualTo(new TreeMap<>(expected));
        balanced(run);
    }

    @Test
    @DisplayName("clean-day: no breaks, two captures after the cutoff, I1 to I9 pass")
    void cleanDay() {
        Run run = start("clean-day");

        assertThat(breaks(run)).isEmpty();
        balanced(run);
        JsonPath detail = get("/api/v1/recon/runs/" + run.id());
        assertThat(detail.getList("reconcilingItems.kind"))
                .containsExactly("CAPTURED_AFTER_CUTOFF", "CAPTURED_AFTER_CUTOFF");
        assertThat(detail.getString("businessDate")).isEqualTo("2026-12-24");
        assertThat(detail.getString("settlementFileName"))
                .isEqualTo("mockpay_settlement_" + run.account() + "_20261224.csv");
        assertThat(detail.getString("bankFileName")).isEqualTo("synthetic_bank_000123456789_20261224.bai2");
        assertThat(detail.getString("bankFormat")).isEqualTo("BAI2");
        assertThat(detail.getString("bankStatementAsOf")).isEqualTo("2026-12-24");
        assertThat(detail.getInt("bankDaysDelivered")).isEqualTo(1);
        assertThat(detail.getInt("bankDaysTotal")).isEqualTo(1);
        assertThat(detail.getLong("stats.eligibleCount")).isEqualTo(42); // 40 charges, 1 refund, 1 payout
        assertThat(detail.getLong("stats.autoMatchRateCountBps")).isEqualTo(10_000);
        assertThat(detail.getString("preparedBy")).isNull();
        JsonPath invariants = get("/api/v1/ledger/invariants?processorAccountId=" + run.account());
        for (String code : List.of("I1", "I2", "I3", "I4", "I5", "I6", "I7", "I8", "I9")) {
            assertThat(invariants.getString("results.find { it.code == '" + code + "' }.status"))
                    .as(code)
                    .isEqualTo("PASS");
        }
        assertThat(get("/api/v1/recon/runs").getList("id")).containsExactly(run.id());
        assertThat(count("orders")).isEqualTo(40);
        assertThat(count("mockpay_ledger")).isEqualTo(40);
        assertThat(jdbc.queryForObject(
                        "select count(*) from journal_entries where created_by = 'recon:clean-day'", Long.class))
                .isEqualTo(42);

        Response settlement = given().get("/api/v1/recon/runs/" + run.id() + "/files/settlement");
        settlement.then().statusCode(200);
        assertThat(settlement.contentType()).startsWith("text/csv");
        assertThat(settlement.header("Content-Disposition"))
                .isEqualTo("inline; filename=mockpay_settlement_" + run.account() + "_20261224.csv");
        assertThat(settlement.asString()).startsWith("automatic_payout_id,");
        Response bank = given().get("/api/v1/recon/runs/" + run.id() + "/files/bank");
        assertThat(bank.contentType()).startsWith("text/plain");
        assertThat(bank.asString()).startsWith("01,SYNTHBK1,LEDGERLN,");
        given().header(IdempotencyFilter.HEADER, "key-recon-no-more-days")
                .post("/api/v1/recon/runs/" + run.id() + "/advance-bank-day")
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("type", org.hamcrest.Matchers.equalTo("urn:ledgerline:problem:recon-bank-day-unavailable"));
    }

    @Test
    @DisplayName("clean-day with a CSV bank statement reconciles the same way")
    void cleanDayCsv() {
        Run run = start("clean-day", "?bankFormat=CSV");

        assertThat(breaks(run)).isEmpty();
        balanced(run);
        assertThat(get("/api/v1/recon/runs/" + run.id()).getString("bankFormat"))
                .isEqualTo("CSV");
        assertThat(given().get("/api/v1/recon/runs/" + run.id() + "/files/bank").contentType())
                .startsWith("text/csv");
    }

    @Test
    @DisplayName("missed-refund: REFUND_NOT_BOOKED")
    void missedRefund() {
        assertScenario("missed-refund", Map.of("REFUND_NOT_BOOKED", 1));
    }

    @Test
    @DisplayName("fee-drift: three FEE_MISMATCH breaks, each with its ledger and processor side")
    void feeDrift() {
        Run run = start("fee-drift");
        assertThat(counts(run)).isEqualTo(Map.of("FEE_MISMATCH", 3));
        balanced(run);

        Map<String, Object> row = breaks(run).getFirst();
        assertThat(row.get("severity")).isEqualTo("SEV3");
        assertThat(row.get("ownerTeam")).isEqualTo("ACCOUNTING");
        assertThat(row.get("agingBucket")).isEqualTo("0-1");
        assertThat(row.get("slaBreached")).isEqualTo(false);
        JsonPath detail = get("/api/v1/recon/breaks/" + row.get("id"));
        assertThat(detail.getString("ledgerSide.entryType")).isEqualTo("CAPTURE");
        assertThat(detail.getLong("ledgerSide.fee")).isEqualTo(detail.getLong("expectedMinor"));
        assertThat(detail.getList("ledgerSide.lines.accountCode")).containsExactly("1100", "6000", "4000");
        assertThat(detail.getString("processorSide.category")).isEqualTo("charge");
        assertThat(detail.getLong("processorSide.fee")).isEqualTo(detail.getLong("actualMinor"));
        assertThat(detail.getString("bankSide")).isNull();
        assertThat(detail.getList("rulesTried.result")).containsExactly("FEE_DIFFERS");
        assertThat(detail.getList("events.event")).containsExactly("OPENED");
        assertThat(detail.getList("allowedResolutionCodes")).containsExactly("BOOKED_ADJUSTMENT", "PSP_ERROR_CLAIMED");
        assertThat(detail.getList("requiresApprovalFor")).containsExactly("BOOKED_ADJUSTMENT");
        assertThat(get("/api/v1/recon/runs/" + run.id() + "/breaks?type=FEE_MISMATCH&layer=L1&status=OPEN")
                        .getList("$"))
                .hasSize(3);
        assertThat(get("/api/v1/recon/runs/" + run.id() + "/breaks?status=RESOLVED")
                        .getList("$"))
                .isEmpty();
    }

    @Test
    @DisplayName("unbooked-dispute: DISPUTE_NOT_BOOKED")
    void unbookedDispute() {
        assertScenario("unbooked-dispute", Map.of("DISPUTE_NOT_BOOKED", 1));
    }

    @Test
    @DisplayName("amount-mismatch: AMOUNT_MISMATCH")
    void amountMismatch() {
        assertScenario("amount-mismatch", Map.of("AMOUNT_MISMATCH", 1));
    }

    @Test
    @DisplayName("missing-items: MISSING_IN_LEDGER and MISSING_AT_PROCESSOR")
    void missingItems() {
        assertScenario("missing-items", Map.of("MISSING_IN_LEDGER", 1, "MISSING_AT_PROCESSOR", 1));
    }

    @Test
    @DisplayName("duplicate-settlement-line: DUPLICATE_SETTLEMENT_LINE and PAYOUT_NETTING_DIFFERENCE")
    void duplicateSettlementLine() {
        assertScenario(
                "duplicate-settlement-line", Map.of("DUPLICATE_SETTLEMENT_LINE", 1, "PAYOUT_NETTING_DIFFERENCE", 1));
    }

    @Test
    @DisplayName("holiday-in-transit: PAYOUT_IN_TRANSIT, then AUTO_CLEARED when the next bank day arrives")
    void holidayInTransit() {
        Run run = start("holiday-in-transit");
        assertThat(counts(run)).isEqualTo(Map.of("PAYOUT_IN_TRANSIT", 1));
        assertThat(breaks(run).getFirst().get("status")).isEqualTo("IN_TRANSIT");
        assertThat(breaks(run).getFirst().get("expectedBy")).isEqualTo("2026-12-30");
        balanced(run);
        JsonPath before = get("/api/v1/recon/runs/" + run.id());
        assertThat(before.getList("reconcilingItems.kind")).contains("IN_TRANSIT");
        assertThat(before.getInt("bankDaysTotal")).isEqualTo(2);

        Response advanced = post("/api/v1/recon/runs/" + run.id() + "/advance-bank-day");
        advanced.then().statusCode(202);
        assertThat(advanced.<Integer>path("bankDaysDelivered")).isEqualTo(2);
        assertThat(advanced.<String>path("outcome")).isEqualTo("INGESTED");

        Map<String, Object> cleared = breaks(run).getFirst();
        assertThat(cleared.get("status")).isEqualTo("AUTO_CLEARED");
        assertThat(cleared.get("resolutionCode")).isEqualTo("MATCHED_LATE");
        JsonPath after = get("/api/v1/recon/runs/" + run.id());
        assertThat(after.getString("bankStatementAsOf")).isEqualTo("2026-12-28");
        assertThat(after.getInt("bankDaysDelivered")).isEqualTo(2);
        assertThat(after.getLong("stats.openBreaks")).isZero();
        assertThat(after.getList("reconcilingItems.kind")).doesNotContain("IN_TRANSIT");
        balanced(run);
        assertThat(get("/api/v1/recon/breaks/" + cleared.get("id")).getList("events.event"))
                .containsExactly("OPENED", "AUTO_CLEARED");
    }

    @Test
    @DisplayName("payout-failed: PAYOUT_REVERSAL_NOT_BOOKED")
    void payoutFailed() {
        assertScenario("payout-failed", Map.of("PAYOUT_REVERSAL_NOT_BOOKED", 1));
    }

    @Test
    @DisplayName("unexpected-bank-items: UNEXPECTED_BANK_CREDIT and UNEXPECTED_BANK_DEBIT")
    void unexpectedBankItems() {
        Run run = start("unexpected-bank-items");
        assertThat(counts(run)).isEqualTo(Map.of("UNEXPECTED_BANK_CREDIT", 1, "UNEXPECTED_BANK_DEBIT", 1));
        balanced(run);
        Map<String, Object> debit = breaks(run).stream()
                .filter(b -> "UNEXPECTED_BANK_DEBIT".equals(b.get("breakType")))
                .findFirst()
                .orElseThrow();
        JsonPath detail = get("/api/v1/recon/breaks/" + debit.get("id"));
        assertThat(detail.getString("bankSide.typeCode")).isEqualTo("698");
        assertThat(detail.getString("bankSide.direction")).isEqualTo("DEBIT");
        assertThat(detail.getString("suggestedAction")).isEqualTo("BOOK_BANK_FEE");
        assertThat(detail.getLong("ledgerEffects.1000")).isEqualTo(-3500);
    }

    @Test
    @DisplayName("ambiguous-payout: two AMBIGUOUS_MATCH breaks with two candidates each")
    void ambiguousPayout() {
        Run run = start("ambiguous-payout");
        assertThat(counts(run)).isEqualTo(Map.of("AMBIGUOUS_MATCH", 2));
        balanced(run);
        for (Map<String, Object> b : breaks(run)) {
            assertThat(b.get("topCandidateScore")).isEqualTo(80);
            assertThat(get("/api/v1/recon/breaks/" + b.get("id")).getList("candidates"))
                    .hasSize(2);
        }
    }

    @Test
    @DisplayName("bank-file-resend: the resend is a duplicate; the correction supersedes the statement")
    void bankFileResend() {
        Run run = start("bank-file-resend");
        assertThat(breaks(run)).isEmpty();
        String firstStatement = jdbc.queryForObject(
                "select bank_statement_id::text from recon_runs where id = ?::uuid", String.class, run.id());

        Response resend = post("/api/v1/recon/runs/" + run.id() + "/advance-bank-day");
        resend.then().statusCode(202);
        assertThat(resend.<String>path("outcome")).isEqualTo("DUPLICATE");
        assertThat(jdbc.queryForObject(
                        "select count(*) from audit_log where kind = 'RECON_FILE_DUPLICATE_IGNORED'", Long.class))
                .isEqualTo(1);

        Response correction = post("/api/v1/recon/runs/" + run.id() + "/advance-bank-day");
        correction.then().statusCode(202);
        assertThat(correction.<String>path("outcome")).isEqualTo("INGESTED");
        String corrected = correction.path("statementId");
        assertThat(jdbc.queryForObject(
                        "select superseded_by::text from bank_statements where id = ?::uuid",
                        String.class,
                        firstStatement))
                .isEqualTo(corrected);
        JsonPath detail = get("/api/v1/recon/runs/" + run.id());
        assertThat(detail.getString("bankFileName")).isEqualTo("synthetic_bank_000123456789_20261224_correction.bai2");
        assertThat(detail.getInt("bankDaysDelivered")).isEqualTo(3);
        assertThat(breaks(run)).isEmpty();
        balanced(run);
        assertThat(jdbc.queryForObject(
                        "select count(*) from journal_entries where entry_type = 'BANK_DEPOSIT'"
                                + " and processor_account_id = ?",
                        Long.class,
                        run.account()))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("bad-day: 16 breaks of ten types, one in transit, and still nothing unexplained")
    void badDay() {
        Run run = start("bad-day");

        Map<String, Integer> expected = new TreeMap<>();
        expected.put("REFUND_NOT_BOOKED", 1);
        expected.put("FEE_MISMATCH", 3);
        expected.put("DISPUTE_NOT_BOOKED", 1);
        expected.put("AMOUNT_MISMATCH", 1);
        expected.put("MISSING_IN_LEDGER", 1);
        expected.put("MISSING_AT_PROCESSOR", 1);
        expected.put("DUPLICATE_SETTLEMENT_LINE", 1);
        expected.put("PAYOUT_NETTING_DIFFERENCE", 1);
        expected.put("PAYOUT_IN_TRANSIT", 1);
        expected.put("PAYOUT_REVERSAL_NOT_BOOKED", 1);
        expected.put("UNEXPECTED_BANK_CREDIT", 1);
        expected.put("UNEXPECTED_BANK_DEBIT", 1);
        expected.put("AMBIGUOUS_MATCH", 2);
        assertThat(counts(run)).isEqualTo(expected);
        assertThat(breaks(run)).hasSize(16);
        assertThat(breaks(run))
                .filteredOn(b -> "IN_TRANSIT".equals(b.get("status")))
                .hasSize(1);
        balanced(run);
        assertThat(get("/api/v1/recon/runs/" + run.id()).getLong("stats.openBreaks"))
                .isEqualTo(16);
    }

    @Test
    @DisplayName("the scenario list, and unknown scenarios, runs and breaks as problems")
    void listAndNotFound() {
        JsonPath list = get("/api/v1/recon/scenarios");
        assertThat(list.getList("slug"))
                .containsExactly(
                        "clean-day",
                        "missed-refund",
                        "fee-drift",
                        "unbooked-dispute",
                        "amount-mismatch",
                        "missing-items",
                        "duplicate-settlement-line",
                        "holiday-in-transit",
                        "payout-failed",
                        "unexpected-bank-items",
                        "ambiguous-payout",
                        "bank-file-resend",
                        "bad-day");
        assertThat(list.getString("[0].title")).isEqualTo("Clean day");
        assertThat(list.getString("[0].watchFor")).isNotBlank();

        post("/api/v1/recon/scenarios/no-such-day")
                .then()
                .statusCode(404)
                .body("type", org.hamcrest.Matchers.equalTo("urn:ledgerline:problem:recon-scenario-not-found"));
        String missing = UUID.randomUUID().toString();
        for (String path : List.of(
                "/api/v1/recon/runs/" + missing,
                "/api/v1/recon/runs/" + missing + "/breaks",
                "/api/v1/recon/runs/" + missing + "/files/bank")) {
            given().get(path)
                    .then()
                    .statusCode(404)
                    .body("type", org.hamcrest.Matchers.equalTo("urn:ledgerline:problem:recon-run-not-found"));
        }
        post("/api/v1/recon/runs/" + missing + "/advance-bank-day")
                .then()
                .statusCode(404)
                .body("type", org.hamcrest.Matchers.equalTo("urn:ledgerline:problem:recon-run-not-found"));
        given().get("/api/v1/recon/breaks/999999")
                .then()
                .statusCode(404)
                .body("type", org.hamcrest.Matchers.equalTo("urn:ledgerline:problem:recon-break-not-found"));
        given().post("/api/v1/recon/scenarios/clean-day")
                .then()
                .statusCode(400)
                .body("type", org.hamcrest.Matchers.equalTo("urn:ledgerline:problem:missing-request-header"));
        post("/api/v1/recon/scenarios/clean-day?bankFormat=PDF")
                .then()
                .statusCode(400)
                .body("type", org.hamcrest.Matchers.equalTo("urn:ledgerline:problem:invalid-parameter"));
    }
}
