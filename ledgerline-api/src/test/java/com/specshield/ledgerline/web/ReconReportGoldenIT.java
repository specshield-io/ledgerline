package com.specshield.ledgerline.web;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.equalTo;

import com.specshield.ledgerline.application.BankStatementSource;
import com.specshield.ledgerline.application.BankStatementSource.BankStatementRequest;
import com.specshield.ledgerline.application.ReconAccountIds;
import com.specshield.ledgerline.application.ReconProperties;
import com.specshield.ledgerline.application.ReconScenarioService;
import com.specshield.ledgerline.domain.recon.BankDay;
import com.specshield.ledgerline.domain.recon.BankFormat;
import com.specshield.ledgerline.domain.recon.ReconScenario;
import com.specshield.ledgerline.domain.recon.ScenarioDataset;
import com.specshield.ledgerline.domain.recon.ScenarioDatasets;
import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.TestPropertySource;

/**
 * The bad-day report end to end, compared with a committed golden file: run, advance a bank day, write one break off
 * with four eyes, prepare and review. The processor account is pinned so every derived synthetic id is stable; the
 * run id and SHA-256 values are normalised. With -Dledgerline.recon.writeSamples=true the test also writes the
 * normalised report to docs/samples (and refreshes the golden file) with the raw generated files next to it.
 */
@TestPropertySource(properties = "ledgerline.recon.enabled=true")
@Import(ReconReportGoldenIT.PinnedAccount.class)
class ReconReportGoldenIT extends ApiTestSupport {

    static final String ACCOUNT = "mp_acct_7f3a9c21";
    static final Instant PINNED = Instant.parse("2026-12-28T15:00:00Z");

    @TestConfiguration
    static class PinnedAccount {
        @Bean
        @Primary
        ReconAccountIds pinnedReconAccountIds() {
            return () -> ACCOUNT;
        }
    }

    @Autowired
    ReconScenarioService scenarios;

    @Autowired
    BankStatementSource bankSource;

    @Autowired
    ReconProperties properties;

    private static JsonPath get(String path) {
        return given().get(path).then().statusCode(200).extract().jsonPath();
    }

    private static Response post(RequestSpecification who, String path, String body) {
        RequestSpecification spec = who.header(IdempotencyFilter.HEADER, "key-golden-" + UUID.randomUUID());
        return body == null
                ? spec.post(path)
                : spec.contentType(ContentType.JSON).body(body).post(path);
    }

    static String sha256(String text) throws Exception {
        return HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    static String normalise(String markdown, String runId) {
        return markdown.replace(runId, "<run-id>")
                .replace(ACCOUNT, "<processor-account>")
                .replaceAll("[0-9a-f]{64}", "<sha256>");
    }

    static String golden() throws IOException {
        try (InputStream in = ReconReportGoldenIT.class.getResourceAsStream("/recon/golden/bad-day-report.md")) {
            return in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    @DisplayName("the reviewed bad-day report matches the golden file, with a three-way proof that ties")
    void badDayReport() throws Exception {
        clock.set(PINNED);
        Response started = post(given(), "/api/v1/recon/scenarios/bad-day", null);
        started.then().statusCode(202);
        String runId = started.path("runId");
        assertThat(started.<String>path("processorAccountId")).isEqualTo(ACCOUNT);
        await().atMost(Duration.ofSeconds(60))
                .pollInterval(Duration.ofMillis(100))
                .until(() ->
                        !"RUNNING".equals(get("/api/v1/recon/runs/" + runId).getString("status")));
        assertThat(get("/api/v1/recon/runs/" + runId).getString("status")).isEqualTo("COMPLETED");

        post(given(), "/api/v1/recon/runs/" + runId + "/advance-bank-day", null)
                .then()
                .statusCode(202);
        List<Map<String, Object>> mismatch = get("/api/v1/recon/runs/" + runId + "/breaks?type=AMOUNT_MISMATCH")
                .getList("$");
        long breakId = ((Number) mismatch.getFirst().get("id")).longValue();
        post(
                        asAdmin(),
                        "/api/v1/admin/recon/breaks/" + breakId + "/propose",
                        "{\"resolutionCode\":\"WRITE_OFF\",\"note\":\"Below materiality\",\"version\":0}")
                .then()
                .statusCode(200);
        post(asChecker(), "/api/v1/admin/recon/breaks/" + breakId + "/approve", "{\"version\":1}")
                .then()
                .statusCode(200)
                .body("status", equalTo("WRITTEN_OFF"));

        // The live report before sign-off: not locked, no hash header.
        Response live = given().accept("text/markdown").get("/api/v1/recon/runs/" + runId + "/report");
        live.then().statusCode(200);
        assertThat(live.contentType()).startsWith("text/markdown");
        assertThat(live.header("X-Report-SHA256")).isNull();
        assertThat(live.asString()).contains("Not reviewed yet");

        post(asAdmin(), "/api/v1/admin/recon/runs/" + runId + "/review", null)
                .then()
                .statusCode(409)
                .body("type", equalTo("urn:ledgerline:problem:recon-signoff-invalid"));
        post(asAdmin(), "/api/v1/admin/recon/runs/" + runId + "/prepare", null)
                .then()
                .statusCode(200)
                .body("preparedBy", equalTo("operator:test-admin"));
        post(asAdmin(), "/api/v1/admin/recon/runs/" + runId + "/prepare", null)
                .then()
                .statusCode(409)
                .body("type", equalTo("urn:ledgerline:problem:recon-signoff-invalid"));
        post(asAdmin(), "/api/v1/admin/recon/runs/" + runId + "/review", null)
                .then()
                .statusCode(409)
                .body("type", equalTo("urn:ledgerline:problem:recon-four-eyes-violation"))
                .body("detail", equalTo("reviewer must differ from preparer"));
        post(asViewer(), "/api/v1/admin/recon/runs/" + runId + "/review", null)
                .then()
                .statusCode(403);
        Response reviewed = post(asChecker(), "/api/v1/admin/recon/runs/" + runId + "/review", null);
        reviewed.then().statusCode(200);
        assertThat(reviewed.<String>path("reviewedBy")).isEqualTo("operator:test-checker");
        String sha = reviewed.path("reportSha256");
        assertThat(sha).matches("[0-9a-f]{64}");

        Response markdown = given().accept("text/markdown").get("/api/v1/recon/runs/" + runId + "/report");
        markdown.then().statusCode(200);
        assertThat(markdown.header("X-Report-SHA256")).isEqualTo(sha);
        String text = markdown.asString();
        assertThat(sha256(text))
                .as("the header is the SHA-256 of the frozen text")
                .isEqualTo(sha);
        // Frozen: later reads return the same bytes even after the clock moves on.
        clock.advance(Duration.ofDays(3));
        assertThat(given().accept("text/markdown")
                        .get("/api/v1/recon/runs/" + runId + "/report")
                        .asString())
                .isEqualTo(text);
        post(asChecker(), "/api/v1/admin/recon/runs/" + runId + "/review", null)
                .then()
                .statusCode(409)
                .body("type", equalTo("urn:ledgerline:problem:recon-signoff-invalid"));

        Response json = given().get("/api/v1/recon/runs/" + runId + "/report");
        json.then().statusCode(200).header("X-Report-SHA256", sha);
        assertThat(json.contentType()).startsWith("application/json");
        JsonPath report = json.jsonPath();
        JsonPath stats = get("/api/v1/recon/runs/" + runId);
        assertThat(report.getList("proofs.accountCode")).containsExactly("1100", "1010", "1000");
        assertThat(report.getLong("proofs[0].unexplainedMinor"))
                .isEqualTo(stats.getLong("stats.unexplainedProcessorMinor"))
                .isZero();
        assertThat(report.getLong("proofs[1].unexplainedMinor"))
                .isEqualTo(stats.getLong("stats.unexplainedInTransitMinor"))
                .isZero();
        assertThat(report.getLong("proofs[2].unexplainedMinor"))
                .isEqualTo(stats.getLong("stats.unexplainedCashMinor"))
                .isZero();
        assertThat(report.getBoolean("processorRollForward.identityHolds")).isTrue();
        assertThat(report.getList("matchResults.layer")).containsExactly("L1", "L2", "L3");
        assertThat(report.getBoolean("signOff.locked")).isTrue();
        assertThat(report.getString("signOff.reportSha256")).isEqualTo(sha);
        assertThat(report.getString("header.bankFile.asOfDate")).isEqualTo("2026-12-28");
        assertThat(report.getList("adjustments.resolutionCode")).containsExactly("WRITE_OFF");
        assertThat(report.getList("adjustments.entryType")).containsExactly("WRITE_OFF");
        assertThat(report.getList("invariants.code"))
                .containsExactly("I1", "I2", "I3", "I4", "I5", "I6", "I7", "I8", "I9", "I10");
        assertThat(report.getList("reconcilingItems.kind"))
                .contains("CAPTURED_AFTER_CUTOFF", "SUSPENSE")
                .doesNotContain("IN_TRANSIT");

        Response csv = given().accept("text/csv").get("/api/v1/recon/runs/" + runId + "/report");
        csv.then().statusCode(200).header("X-Report-SHA256", sha);
        assertThat(csv.contentType()).startsWith("text/csv");
        List<String> rows = csv.asString().lines().toList();
        assertThat(rows.getFirst())
                .isEqualTo("break_id,layer,break_type,severity,status,owner_team,order_id,payment_id,payout_id,"
                        + "expected,actual,amount,opened_at,age_business_days,aging_bucket,sla_due_at,resolution_code,"
                        + "proposed_by,approved_by");
        assertThat(rows).hasSize(17); // the header and 16 breaks
        given().accept("image/png")
                .get("/api/v1/recon/runs/" + runId + "/report")
                .then()
                .statusCode(406);

        String normalised = normalise(text, runId);
        if (Boolean.getBoolean("ledgerline.recon.writeSamples")) {
            // Approving a new golden: write it (and the samples) instead of comparing with the stale classpath copy.
            writeSamples(normalised, runId);
            return;
        }
        String golden = golden();
        assertThat(golden)
                .as("the golden file exists; create it with -Dledgerline.recon.writeSamples=true")
                .isNotNull();
        assertThat(normalised).isEqualTo(golden);
    }

    /** The normalised report, the golden file, and the raw synthetic files the run reconciled. */
    private void writeSamples(String normalised, String runId) throws IOException {
        String samples = System.getProperty("ledgerline.recon.samples.output");
        String goldenOut = System.getProperty("ledgerline.recon.golden.output");
        assertThat(samples).as("failsafe sets ledgerline.recon.samples.output").isNotBlank();
        assertThat(goldenOut).as("failsafe sets ledgerline.recon.golden.output").isNotBlank();
        Path dir = Path.of(samples).toAbsolutePath().normalize();
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("recon-report-bad-day.md"), normalised, StandardCharsets.UTF_8);
        Path golden = Path.of(goldenOut).toAbsolutePath().normalize();
        Files.createDirectories(golden.getParent());
        Files.writeString(golden, normalised, StandardCharsets.UTF_8);

        Map<String, Object> settlement = jdbc.queryForMap(
                "select f.file_name, f.raw_content from settlement_files f join recon_runs r on r.settlement_file_id = f.id"
                        + " where r.id = ?::uuid",
                runId);
        Files.writeString(
                dir.resolve((String) settlement.get("file_name")),
                (String) settlement.get("raw_content"),
                StandardCharsets.UTF_8);
        Map<String, Object> day1 = jdbc.queryForMap(
                "select file_name, raw_content from bank_statements where processor_account_id = ?"
                        + " order by as_of_date, received_at, id limit 1",
                ACCOUNT);
        Files.writeString(
                dir.resolve((String) day1.get("file_name")), (String) day1.get("raw_content"), StandardCharsets.UTF_8);
        ScenarioDataset dataset = scenarios.dataset(ReconScenario.BAD_DAY, ACCOUNT);
        BankDay first = dataset.bankDays().getFirst();
        BankStatementSource.GeneratedBankStatement csv = bankSource.generate(new BankStatementRequest(
                ACCOUNT,
                properties.bankAccountRef(),
                first.asOf(),
                BankFormat.CSV,
                ScenarioDatasets.openingOf(dataset, 0, properties.openingBalanceMinor()),
                first.groupStatus(),
                first.lines()));
        Files.writeString(dir.resolve(csv.fileName()), csv.content(), StandardCharsets.UTF_8);
    }
}
