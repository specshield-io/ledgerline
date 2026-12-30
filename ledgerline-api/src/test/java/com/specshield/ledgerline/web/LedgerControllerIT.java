package com.specshield.ledgerline.web;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import com.specshield.ledgerline.application.LedgerService;
import com.specshield.ledgerline.demo.DemoReset;
import com.specshield.ledgerline.domain.Money;
import com.specshield.ledgerline.domain.ledger.EntrySource;
import com.specshield.ledgerline.domain.ledger.PostingRules;
import io.restassured.path.json.JsonPath;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** The read-only ledger endpoints over HTTP, on the seeded demo data. Synthetic data only. */
class LedgerControllerIT extends ApiTestSupport {

    @Autowired
    DemoReset demoReset;

    @Autowired
    LedgerService ledger;

    @BeforeEach
    void seed() {
        assertThat(demoReset.reset("test:ledger-api")).isEqualTo(DemoReset.Outcome.DONE);
    }

    private static JsonPath getOk(String path) {
        return given().get(path).then().statusCode(200).extract().jsonPath();
    }

    private static String status(JsonPath report, String code) {
        return report.getString("results.find { it.code == '" + code + "' }.status");
    }

    @Test
    @DisplayName("after a demo reset I1 to I6 pass and I7 to I9 are not applicable")
    void invariantsAfterReset() {
        JsonPath report = getOk("/api/v1/ledger/invariants");

        assertThat(report.getString("processorAccountId")).isEqualTo("mp_acct_live");
        assertThat(report.getString("evaluatedAt")).isNotBlank();
        assertThat(report.getList("results.code"))
                .containsExactly("I1", "I2", "I3", "I4", "I5", "I6", "I7", "I8", "I9", "I10");
        for (String code : List.of("I1", "I2", "I3", "I4", "I5", "I6", "I10")) {
            assertThat(status(report, code)).as(code).isEqualTo("PASS");
        }
        for (String code : List.of("I7", "I8", "I9")) {
            assertThat(status(report, code)).as(code).isEqualTo("NOT_APPLICABLE");
        }
        assertThat(report.getInt("passed")).isEqualTo(7);
        assertThat(report.getInt("failed")).isZero();
        assertThat(report.getInt("notApplicable")).isEqualTo(3);
        Map<String, Object> i5 = report.getMap("results.find { it.code == 'I5' }");
        assertThat(i5.get("name")).isEqualTo("ONE_CAPTURE_PER_PAID_ORDER");
        assertThat((String) i5.get("howChecked")).isNotBlank();
        assertThat((String) i5.get("title")).isNotBlank();
    }

    @Test
    @DisplayName("a paid order without a capture fails I5, and a refund beyond the capture fails I6")
    void invariantsFail() {
        UUID created = jdbc.queryForObject(
                "select id from orders where status = 'CREATED' order by merchant_ref limit 1", UUID.class);
        jdbc.update("update orders set status = 'PAID' where id = ?", created);
        UUID paid = jdbc.queryForObject(
                "select id from orders where status = 'PAID' and refunded_minor = 0 and id <> ? order by merchant_ref"
                        + " limit 1",
                UUID.class,
                created);
        long amount = jdbc.queryForObject("select amount_minor from orders where id = ?", Long.class, paid);
        ledger.post(
                PostingRules.refund(
                        new EntrySource(
                                ledger.newEntryId(),
                                "RECON_SEED",
                                "too-much-" + paid,
                                "mp_acct_live",
                                Instant.parse("2026-12-24T00:00:00Z")),
                        paid,
                        null,
                        Money.usd(amount + 1)),
                "test");

        JsonPath report = getOk("/api/v1/ledger/invariants");

        assertThat(status(report, "I5")).isEqualTo("FAIL");
        assertThat(report.getList("results.find { it.code == 'I5' }.offendingRefs"))
                .containsExactly(created.toString());
        assertThat(status(report, "I6")).isEqualTo("FAIL");
        assertThat(report.getList("results.find { it.code == 'I6' }.offendingRefs"))
                .containsExactly(paid.toString());
        assertThat(report.getInt("failed")).isEqualTo(2);
    }

    @Test
    @DisplayName("the trial balance lists all 11 accounts and total debits equal total credits")
    void trialBalance() {
        JsonPath tb = getOk("/api/v1/ledger/trial-balance");

        assertThat(tb.getString("processorAccountId")).isEqualTo("mp_acct_live");
        assertThat(tb.getList("rows.accountCode"))
                .containsExactly(
                        "1000", "1010", "1100", "1900", "3000", "4000", "4900", "6000", "6010", "6020", "6900");
        assertThat(tb.getLong("totalDebitsMinor")).isPositive().isEqualTo(tb.getLong("totalCreditsMinor"));
        long revenue = jdbc.queryForObject(
                "select sum(amount_minor) from orders where status in ('PAID', 'PARTIALLY_REFUNDED', 'REFUNDED')",
                Long.class);
        Map<String, Object> sales = tb.getMap("rows.find { it.accountCode == '4000' }");
        assertThat(((Number) sales.get("creditsMinor")).longValue()).isEqualTo(revenue);
        assertThat(((Number) sales.get("balanceMinor")).longValue()).isEqualTo(-revenue);
        assertThat(sales.get("normalSide")).isEqualTo("C");

        JsonPath other = getOk("/api/v1/ledger/trial-balance?processorAccountId=mp_acct_0a1b2c3d");
        assertThat(other.getLong("totalDebitsMinor")).isZero();
        assertThat(other.getList("rows")).hasSize(11);
    }

    @Test
    @DisplayName("entries?orderId= returns the seeded capture of a paid order with its three lines")
    void entriesForOrder() {
        Map<String, Object> order = jdbc.queryForMap(
                "select id, amount_minor from orders where status = 'PAID' order by merchant_ref limit 1");

        JsonPath list = getOk("/api/v1/ledger/entries?orderId=" + order.get("id"));

        assertThat(list.getList("entries")).hasSize(1);
        assertThat(list.getString("entries[0].entryType")).isEqualTo("CAPTURE");
        assertThat(list.getString("entries[0].sourceType")).isEqualTo("DEMO_SEED");
        assertThat(list.getString("entries[0].sourceId"))
                .isEqualTo(order.get("id").toString());
        assertThat(list.getList("entries[0].lines.accountCode")).containsExactly("1100", "6000", "4000");
        assertThat(list.getList("entries[0].lines.lineNo", Integer.class)).containsExactly(1, 2, 3);
        assertThat(list.getList("entries[0].lines.side")).containsExactly("D", "D", "C");
        assertThat(list.getLong("entries[0].lines[2].amountMinor"))
                .isEqualTo(((Number) order.get("amount_minor")).longValue());
    }

    @Test
    @DisplayName("entries are newest first, limited, and filtered by processor account")
    void entriesFilters() {
        JsonPath three = getOk("/api/v1/ledger/entries?limit=3");
        assertThat(three.getList("entries")).hasSize(3);
        List<String> times = three.getList("entries.effectiveAt");
        assertThat(Instant.parse(times.get(0))).isAfterOrEqualTo(Instant.parse(times.get(1)));
        assertThat(three.getList("entries.lines"))
                .allSatisfy(lines -> assertThat((List<?>) lines).isNotEmpty());

        assertThat(getOk("/api/v1/ledger/entries?processorAccountId=mp_acct_live")
                        .getList("entries"))
                .hasSize(17); // 12 seeded captures and 5 seeded refunds
        assertThat(getOk("/api/v1/ledger/entries?processorAccountId=mp_acct_0a1b2c3d")
                        .getList("entries"))
                .isEmpty();
        assertThat(getOk("/api/v1/ledger/entries?paymentId=mp_000000000000").getList("entries"))
                .isEmpty();
    }

    @Test
    @DisplayName("invalid filters are validation problems")
    void validation() {
        for (String path : List.of(
                "/api/v1/ledger/entries?limit=0",
                "/api/v1/ledger/entries?limit=201",
                "/api/v1/ledger/entries?paymentId=bad%20id",
                "/api/v1/ledger/invariants?processorAccountId=acct_live",
                "/api/v1/ledger/trial-balance?processorAccountId=MP_ACCT_X")) {
            given().get(path)
                    .then()
                    .statusCode(400)
                    .contentType("application/problem+json")
                    .body("type", org.hamcrest.Matchers.equalTo("urn:ledgerline:problem:validation-error"));
        }
        given().get("/api/v1/ledger/entries?orderId=not-a-uuid")
                .then()
                .statusCode(400)
                .body("type", org.hamcrest.Matchers.equalTo("urn:ledgerline:problem:invalid-parameter"));
    }
}
