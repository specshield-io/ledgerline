package com.specshield.ledgerline.web;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.equalTo;

import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/** Operators working reconciliation breaks over the admin API, with four eyes and resolution postings. */
@TestPropertySource(properties = "ledgerline.recon.enabled=true")
class BreakQueueIT extends ApiTestSupport {

    record Run(String id, String account) {}

    private static JsonPath get(String path) {
        return given().get(path).then().statusCode(200).extract().jsonPath();
    }

    private static Run start(String slug) {
        Response started = given().header(IdempotencyFilter.HEADER, "key-queue-" + UUID.randomUUID())
                .post("/api/v1/recon/scenarios/" + slug);
        started.then().statusCode(202);
        String id = started.path("runId");
        await().atMost(Duration.ofSeconds(60))
                .pollInterval(Duration.ofMillis(100))
                .until(() -> !"RUNNING".equals(get("/api/v1/recon/runs/" + id).getString("status")));
        assertThat(get("/api/v1/recon/runs/" + id).getString("status")).isEqualTo("COMPLETED");
        return new Run(id, started.path("processorAccountId"));
    }

    private static List<Map<String, Object>> breaks(Run run, String type) {
        return get("/api/v1/recon/runs/" + run.id() + "/breaks?type=" + type).getList("$");
    }

    private static long breakId(Run run, String type) {
        return ((Number) breaks(run, type).getFirst().get("id")).longValue();
    }

    private static JsonPath detail(long id) {
        return get("/api/v1/recon/breaks/" + id);
    }

    private static Response action(RequestSpecification who, long id, String action, String key, String body) {
        return who.contentType(ContentType.JSON)
                .header(IdempotencyFilter.HEADER, key)
                .body(body)
                .post("/api/v1/admin/recon/breaks/" + id + "/" + action);
    }

    private static Response action(RequestSpecification who, long id, String action, String body) {
        return action(who, id, action, "key-" + action + "-" + UUID.randomUUID(), body);
    }

    private static String invariant(Run run, String code) {
        return get("/api/v1/ledger/invariants?processorAccountId=" + run.account())
                .getString("results.find { it.code == '" + code + "' }.status");
    }

    private long entries(Run run, String type) {
        return jdbc.queryForObject(
                "select count(*) from journal_entries where processor_account_id = ? and entry_type = ?",
                Long.class,
                run.account(),
                type);
    }

    private List<String> auditKinds(long breakId) {
        return jdbc.queryForList(
                "select kind from audit_log where kind like 'RECON_BREAK_%' and (detail ->> 'breakId')::bigint = ?"
                        + " order by id",
                String.class, breakId);
    }

    @Test
    @DisplayName("a write-off needs a second admin: the proposer cannot approve it, the checker can")
    void writeOffFourEyes() {
        Run run = start("amount-mismatch");
        long id = breakId(run, "AMOUNT_MISMATCH");
        JsonPath before = detail(id);
        assertThat(before.getList("allowedResolutionCodes")).containsExactly("PSP_ERROR_CLAIMED", "WRITE_OFF");
        assertThat(before.getList("requiresApprovalFor")).containsExactly("WRITE_OFF");
        assertThat(before.getLong("version")).isZero();

        Response proposed = action(
                asAdmin(),
                id,
                "propose",
                "{\"resolutionCode\":\"WRITE_OFF\",\"note\":\"Below materiality\",\"version\":0}");
        proposed.then().statusCode(200);
        assertThat(proposed.<String>path("status")).isEqualTo("PENDING_APPROVAL");
        assertThat(proposed.<String>path("proposedBy")).isEqualTo("operator:test-admin");
        assertThat(proposed.<String>path("resolutionNote")).isEqualTo("Below materiality");
        assertThat(proposed.<Integer>path("version")).isEqualTo(1);
        assertThat(proposed.<List<String>>path("allowedResolutionCodes")).isEmpty();
        assertThat(entries(run, "WRITE_OFF")).isZero();

        action(asAdmin(), id, "approve", "{\"version\":1}")
                .then()
                .statusCode(409)
                .contentType("application/problem+json")
                .body("type", equalTo("urn:ledgerline:problem:recon-four-eyes-violation"))
                .body("detail", equalTo("approver must differ from proposer"));

        Response approved = action(asChecker(), id, "approve", "{\"note\":\"Agreed\",\"version\":1}");
        approved.then().statusCode(200);
        assertThat(approved.<String>path("status")).isEqualTo("WRITTEN_OFF");
        assertThat(approved.<String>path("resolutionCode")).isEqualTo("WRITE_OFF");
        assertThat(approved.<String>path("approvedBy")).isEqualTo("operator:test-checker");
        assertThat(approved.<String>path("adjustmentEntryId")).isNotNull();
        assertThat(approved.<List<String>>path("events.event")).containsExactly("OPENED", "PROPOSED", "APPROVED");

        assertThat(entries(run, "WRITE_OFF")).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                        "select created_by from journal_entries where source_type = 'RECON_BREAK' and source_id = ?",
                        String.class,
                        id + ":WRITE_OFF"))
                .isEqualTo("operator:test-checker");
        assertThat(invariant(run, "I7")).isEqualTo("PASS");
        assertThat(auditKinds(id)).containsExactly("RECON_BREAK_PROPOSED", "RECON_BREAK_APPROVED");
        assertThat(jdbc.queryForObject("select actor from audit_log where kind = 'RECON_BREAK_APPROVED'", String.class))
                .isEqualTo("operator:test-checker");
        JsonPath runAfter = get("/api/v1/recon/runs/" + run.id());
        assertThat(runAfter.getLong("stats.openBreaks")).isZero();
        assertThat(runAfter.getLong("stats.unexplainedProcessorMinor")).isZero();

        action(asChecker(), id, "approve", "{\"version\":2}")
                .then()
                .statusCode(409)
                .body("type", equalTo("urn:ledgerline:problem:recon-break-transition-invalid"));
    }

    @Test
    @DisplayName("a fee adjustment is rejected once, proposed again and approved: a FEE_ADJUSTMENT is booked")
    void feeAdjustment() {
        Run run = start("fee-drift");
        long id = breakId(run, "FEE_MISMATCH");

        Response assigned =
                action(asAdmin(), id, "assign", "{\"ownerTeam\":\"ACCOUNTING\",\"note\":\"mine\",\"version\":0}");
        assigned.then().statusCode(200);
        assertThat(assigned.<String>path("status")).isEqualTo("INVESTIGATING");
        assertThat(assigned.<String>path("ownerTeam")).isEqualTo("ACCOUNTING");

        String propose = "{\"resolutionCode\":\"BOOKED_ADJUSTMENT\",\"note\":\"Book the extra fee\",\"version\":%d}";
        assertThat(action(asAdmin(), id, "propose", propose.formatted(1)).<String>path("status"))
                .isEqualTo("PENDING_APPROVAL");
        Response rejected = action(asChecker(), id, "reject", "{\"note\":\"Check the contract first\",\"version\":2}");
        rejected.then().statusCode(200);
        assertThat(rejected.<String>path("status")).isEqualTo("INVESTIGATING");
        assertThat(rejected.<String>path("proposedBy")).isNull();
        assertThat(rejected.<String>path("resolutionCode")).isNull();

        assertThat(action(asAdmin(), id, "propose", propose.formatted(3)).<String>path("status"))
                .isEqualTo("PENDING_APPROVAL");
        Response approved = action(asChecker(), id, "approve", "{\"version\":4}");
        approved.then().statusCode(200);
        assertThat(approved.<String>path("status")).isEqualTo("RESOLVED");
        assertThat(approved.<List<String>>path("events.event"))
                .containsExactly("OPENED", "ASSIGNED", "PROPOSED", "REJECTED", "PROPOSED", "APPROVED");
        assertThat(entries(run, "FEE_ADJUSTMENT")).isEqualTo(1);
        assertThat(invariant(run, "I7")).isEqualTo("PASS");
        assertThat(auditKinds(id))
                .containsExactly(
                        "RECON_BREAK_ASSIGNED",
                        "RECON_BREAK_PROPOSED",
                        "RECON_BREAK_REJECTED",
                        "RECON_BREAK_PROPOSED",
                        "RECON_BREAK_APPROVED");

        action(asAdmin(), id, "propose", propose.formatted(0))
                .then()
                .statusCode(409)
                .body("type", equalTo("urn:ledgerline:problem:recon-break-transition-invalid"))
                .body("detail", org.hamcrest.Matchers.containsString("stale"));
    }

    @Test
    @DisplayName("matching an ambiguous payout by hand resolves it at once, deposits it and narrows its sibling")
    void matchManually() {
        Run run = start("ambiguous-payout");
        List<Map<String, Object>> ambiguous = breaks(run, "AMBIGUOUS_MATCH");
        long id = ((Number) ambiguous.get(0).get("id")).longValue();
        long sibling = ((Number) ambiguous.get(1).get("id")).longValue();
        String candidate = detail(id).getString("candidates[0].ref");
        assertThat(detail(id).getList("requiresApprovalFor")).isEmpty();
        long deposits = entries(run, "BANK_DEPOSIT");

        action(asAdmin(), id, "propose", "{\"resolutionCode\":\"MATCHED_MANUALLY\",\"note\":\"x\",\"version\":0}")
                .then()
                .statusCode(409)
                .body("detail", org.hamcrest.Matchers.containsString("candidateRef"));
        action(
                        asAdmin(),
                        id,
                        "propose",
                        "{\"resolutionCode\":\"MATCHED_MANUALLY\",\"note\":\"x\",\"candidateRef\":\"999999\",\"version\":0}")
                .then()
                .statusCode(409)
                .body("detail", org.hamcrest.Matchers.containsString("not one of"));

        Response matched = action(
                asAdmin(),
                id,
                "propose",
                "{\"resolutionCode\":\"MATCHED_MANUALLY\",\"note\":\"Same value date as the payout\",\"candidateRef\":\""
                        + candidate + "\",\"version\":0}");
        matched.then().statusCode(200);
        assertThat(matched.<String>path("status")).isEqualTo("RESOLVED");
        assertThat(matched.<String>path("proposedCandidateRef")).isEqualTo(candidate);
        assertThat(entries(run, "BANK_DEPOSIT")).isEqualTo(deposits + 1);
        assertThat(jdbc.queryForObject(
                        "select count(*) from recon_matches where run_id = ?::uuid and rule_id = 'MANUAL'"
                                + " and bank_line_id = ? and matched_by = 'operator:test-admin'",
                        Long.class,
                        run.id(),
                        Long.parseLong(candidate)))
                .isEqualTo(1);
        JsonPath narrowed = detail(sibling);
        assertThat(narrowed.getList("candidates")).hasSize(1);
        assertThat(narrowed.getString("candidates[0].ref")).isNotEqualTo(candidate);
        assertThat(narrowed.getString("suggestedAction")).isEqualTo("MATCH_REMAINING_CANDIDATE");
        assertThat(narrowed.getLong("version")).isEqualTo(1);
        for (String code : List.of("I7", "I8", "I9")) {
            assertThat(invariant(run, code)).as(code).isEqualTo("PASS");
        }
    }

    @Test
    @DisplayName("booking a missed payout reversal posts PAYOUT_REVERSAL and keeps I7 and I8 tied")
    void payoutReversal() {
        Run run = start("payout-failed");
        long id = breakId(run, "PAYOUT_REVERSAL_NOT_BOOKED");

        action(
                        asAdmin(),
                        id,
                        "propose",
                        "{\"resolutionCode\":\"BOOKED_ADJUSTMENT\",\"note\":\"Reverse it\",\"version\":0}")
                .then()
                .statusCode(200)
                .body("status", equalTo("PENDING_APPROVAL"));
        action(asChecker(), id, "approve", "{\"version\":1}")
                .then()
                .statusCode(200)
                .body("status", equalTo("RESOLVED"));

        assertThat(entries(run, "PAYOUT_REVERSAL")).isEqualTo(1);
        assertThat(invariant(run, "I7")).isEqualTo("PASS");
        assertThat(invariant(run, "I8")).isEqualTo("PASS");
        assertThat(breaks(run, "PAYOUT_REVERSAL_NOT_BOOKED").getFirst().get("status"))
                .isEqualTo("RESOLVED");
    }

    @Test
    @DisplayName("validation, roles and idempotent replays")
    void guards() {
        Run run = start("fee-drift");
        long id = breakId(run, "FEE_MISMATCH");

        action(asAdmin(), id, "reject", "{\"version\":0}")
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("type", equalTo("urn:ledgerline:problem:validation-error"));
        action(asViewer(), id, "assign", "{\"ownerTeam\":\"ACCOUNTING\",\"version\":0}")
                .then()
                .statusCode(403);
        action(given(), id, "assign", "{\"ownerTeam\":\"ACCOUNTING\",\"version\":0}")
                .then()
                .statusCode(401);
        asAdmin()
                .contentType(ContentType.JSON)
                .body("{\"ownerTeam\":\"ACCOUNTING\",\"version\":0}")
                .post("/api/v1/admin/recon/breaks/" + id + "/assign")
                .then()
                .statusCode(400)
                .body("type", equalTo("urn:ledgerline:problem:missing-request-header"));
        action(asAdmin(), 999_999, "assign", "{\"ownerTeam\":\"ACCOUNTING\",\"version\":0}")
                .then()
                .statusCode(404)
                .body("type", equalTo("urn:ledgerline:problem:recon-break-not-found"));
        action(asAdmin(), id, "propose", "{\"resolutionCode\":\"WRITE_OFF\",\"note\":\"x\",\"version\":0}")
                .then()
                .statusCode(409)
                .body("type", equalTo("urn:ledgerline:problem:recon-break-transition-invalid"));

        String body = "{\"resolutionCode\":\"PSP_ERROR_CLAIMED\",\"note\":\"Claimed from MockPay\",\"version\":0}";
        Response first = action(asAdmin(), id, "propose", "key-queue-replay-0001", body);
        first.then().statusCode(200);
        assertThat(first.<String>path("status")).isEqualTo("RESOLVED");
        Response replay = action(asAdmin(), id, "propose", "key-queue-replay-0001", body);
        replay.then().statusCode(200).header("Idempotent-Replayed", "true");
        assertThat(replay.asString()).isEqualTo(first.asString());
        assertThat(jdbc.queryForObject(
                        "select count(*) from recon_break_events where break_id = ? and event = 'PROPOSED'",
                        Long.class,
                        id))
                .isEqualTo(1);
        // A claim stays a reconciling item: its effect still explains 1100.
        assertThat(invariant(run, "I7")).isEqualTo("PASS");
    }
}
