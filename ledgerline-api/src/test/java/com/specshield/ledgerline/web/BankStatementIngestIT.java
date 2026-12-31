package com.specshield.ledgerline.web;

import static com.specshield.ledgerline.ReconSamples.ACCOUNT;
import static com.specshield.ledgerline.ReconSamples.BANK_ACCOUNT;
import static com.specshield.ledgerline.ReconSamples.DAY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.specshield.ledgerline.ReconSamples;
import com.specshield.ledgerline.application.BankStatementIngestService;
import com.specshield.ledgerline.application.BankStatementSource;
import com.specshield.ledgerline.application.BankStatementSource.BankActivity;
import com.specshield.ledgerline.application.BankStatementSource.BankStatementRequest;
import com.specshield.ledgerline.application.BankStatementSource.GeneratedBankStatement;
import com.specshield.ledgerline.application.BankStatementStore;
import com.specshield.ledgerline.application.IngestResult;
import com.specshield.ledgerline.application.LedgerInvariantService;
import com.specshield.ledgerline.application.LedgerService;
import com.specshield.ledgerline.application.ReconIngestException;
import com.specshield.ledgerline.domain.Money;
import com.specshield.ledgerline.domain.ledger.EntrySource;
import com.specshield.ledgerline.domain.ledger.InvariantCode;
import com.specshield.ledgerline.domain.ledger.InvariantResult;
import com.specshield.ledgerline.domain.ledger.InvariantStatus;
import com.specshield.ledgerline.domain.ledger.PostingRules;
import com.specshield.ledgerline.domain.recon.BankFormat;
import com.specshield.ledgerline.domain.recon.BankStatementLine;
import com.specshield.ledgerline.domain.recon.Direction;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/** Synthetic bank statements from the gated generator through the ingest into V8. Synthetic data only. */
@TestPropertySource(properties = "ledgerline.recon.enabled=true")
class BankStatementIngestIT extends ApiTestSupport {

    @Autowired
    BankStatementSource source;

    @Autowired
    BankStatementIngestService ingest;

    @Autowired
    BankStatementStore statements;

    @Autowired
    LedgerService ledger;

    @Autowired
    LedgerInvariantService invariants;

    GeneratedBankStatement statement(BankFormat format, Integer groupStatus) {
        return source.generate(ReconSamples.exampleStatement(ACCOUNT, format, groupStatus, true));
    }

    private static InvariantResult result(List<InvariantResult> results, InvariantCode code) {
        return results.stream().filter(r -> r.code() == code).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("a BAI2 statement is stored with its lines; its closing balance makes I9 applicable")
    void bai2() {
        GeneratedBankStatement file = statement(BankFormat.BAI2, null);

        IngestResult result = ingest.ingest(ACCOUNT, file);

        assertThat(result.outcome()).isEqualTo(IngestResult.Outcome.INGESTED);
        assertThat(result.rows()).isEqualTo(3);
        Map<String, Object> row = jdbc.queryForMap("select * from bank_statements where id = ?", result.id());
        assertThat(row.get("format")).isEqualTo("BAI2");
        assertThat(row.get("file_name")).isEqualTo("synthetic_bank_000123456789_20261224.bai2");
        assertThat(row.get("account_ref")).isEqualTo(BANK_ACCOUNT);
        assertThat(((Number) row.get("group_status")).intValue()).isEqualTo(1);
        assertThat(((Number) row.get("as_of_modifier")).intValue()).isEqualTo(2);
        assertThat(((Number) row.get("opening_ledger_minor")).longValue()).isEqualTo(1_500_000);
        assertThat(row.get("raw_content")).isEqualTo(file.content());
        assertThat(row.get("superseded_by")).isNull();

        List<BankStatementLine> lines = statements.lines(result.id());
        assertThat(lines).extracting(BankStatementLine::lineNo).containsExactly(1, 2, 3);
        BankStatementLine deposit = lines.getFirst();
        assertThat(deposit.text()).isEqualTo("MOCKPAY TRANSFER PO-7F3A9C21 LEDGERLINE DEMO TRACE 000000010000001");
        assertThat(deposit.customerRef()).isEqualTo("PO-7F3A9C21");
        assertThat(deposit.direction()).isEqualTo(Direction.CREDIT);
        assertThat(deposit.amountMinor()).isEqualTo(218_437);
        assertThat(deposit.valueDate()).isEqualTo(DAY);
        assertThat(lines.get(2).direction()).isEqualTo(Direction.DEBIT);
        assertThat(lines.get(2).customerRef()).isNull();

        assertThat(statements.latestClosingLedger(ACCOUNT)).contains(1_739_937L);
        assertThat(statements.latestAsOfDate(ACCOUNT)).contains(DAY);
        assertThat(statements.latestClosingLedger("mp_acct_0a1b2c3d")).isEmpty();
        assertThat(statements.findCurrent(ACCOUNT, BANK_ACCOUNT, DAY)).contains(result.id());
        InvariantResult i9 = result(invariants.evaluate(ACCOUNT), InvariantCode.CASH_TIES_TO_BANK);
        assertThat(i9.status()).isEqualTo(InvariantStatus.FAIL); // the ledger has no cash entries for this account
        assertThat(i9.expectedMinor()).isEqualTo(1_739_937);
    }

    @Test
    @DisplayName("the same bytes twice are stored once; the repeat is audited as a duplicate")
    void duplicateBytes() {
        IngestResult first = ingest.ingest(ACCOUNT, statement(BankFormat.BAI2, null));

        IngestResult second = ingest.ingest(ACCOUNT, statement(BankFormat.BAI2, null));

        assertThat(second.outcome()).isEqualTo(IngestResult.Outcome.DUPLICATE);
        assertThat(second.id()).isEqualTo(first.id());
        assertThat(count("bank_statements")).isEqualTo(1);
        assertThat(count("bank_statement_lines")).isEqualTo(3);
        assertThat(jdbc.queryForList("select kind from audit_log order by id", String.class))
                .containsExactly("RECON_FILE_INGESTED", "RECON_FILE_DUPLICATE_IGNORED");
    }

    @Test
    @DisplayName("a group-status-3 correction supersedes the statement it corrects")
    void correctionSupersedes() {
        IngestResult original = ingest.ingest(ACCOUNT, statement(BankFormat.BAI2, null));
        BankStatementRequest example = ReconSamples.exampleStatement(ACCOUNT, BankFormat.BAI2, 3, true);
        List<BankActivity> lines = new ArrayList<>(example.lines());
        lines.set(2, new BankActivity("698", 3600, DAY, "S0000003", null, "MONTHLY SERVICE FEE", List.of()));
        GeneratedBankStatement correction = source.generate(new BankStatementRequest(
                ACCOUNT, BANK_ACCOUNT, DAY, BankFormat.BAI2, example.openingMinor(), 3, lines));

        IngestResult corrected = ingest.ingest(ACCOUNT, correction);

        assertThat(corrected.supersededId()).isEqualTo(original.id());
        assertThat(jdbc.queryForObject(
                        "select superseded_by from bank_statements where id = ?", UUID.class, original.id()))
                .isEqualTo(corrected.id());
        assertThat(jdbc.queryForObject(
                        "select file_name from bank_statements where id = ?", String.class, corrected.id()))
                .isEqualTo("synthetic_bank_000123456789_20261224_correction.bai2");
        assertThat(statements.findCurrent(ACCOUNT, BANK_ACCOUNT, DAY)).contains(corrected.id());
        assertThat(statements.latestClosingLedger(ACCOUNT)).contains(1_739_837L);
        assertThat(jdbc.queryForObject(
                        "select detail ->> 'supersedes' from audit_log order by id desc limit 1", String.class))
                .isEqualTo(original.id().toString());
        assertThatThrownBy(() -> statements.markSuperseded(original.id(), corrected.id()))
                .hasMessageContaining("is missing or already superseded");
    }

    @Test
    @DisplayName("a BAI2 file whose 49 account total is off by 1 is rejected and nothing is stored")
    void tamperedBai2() {
        GeneratedBankStatement good = statement(BankFormat.BAI2, null);
        GeneratedBankStatement tampered = new GeneratedBankStatement(
                good.fileName(), BankFormat.BAI2, good.content().replace("49,3733811,6/", "49,3733812,6/"));

        assertThatThrownBy(() -> ingest.ingest(ACCOUNT, tampered)).isInstanceOf(ReconIngestException.class);
        assertThat(count("bank_statements")).isZero();
        assertThat(count("audit_log")).isZero();
    }

    @Test
    @DisplayName("a CSV statement is stored with the account and as-of date from its file name")
    void csv() {
        GeneratedBankStatement file =
                source.generate(ReconSamples.exampleStatement(ACCOUNT, BankFormat.CSV, null, false));

        IngestResult result = ingest.ingest(ACCOUNT, file);

        Map<String, Object> row = jdbc.queryForMap("select * from bank_statements where id = ?", result.id());
        assertThat(row.get("format")).isEqualTo("CSV");
        assertThat(row.get("account_ref")).isEqualTo(BANK_ACCOUNT);
        assertThat(row.get("as_of_date")).hasToString("2026-12-24");
        assertThat(row.get("group_status")).isNull();
        assertThat(((Number) row.get("closing_ledger_minor")).longValue()).isEqualTo(1_739_937);
        assertThat(statements.lines(result.id())).hasSize(3);
    }

    @Test
    @DisplayName("an unidentified receipt more than 2 business days before the latest statement fails I10")
    void agedSuspense() {
        UUID receipt = ledger.newEntryId();
        ledger.post(
                PostingRules.unidentifiedReceipt(
                        new EntrySource(
                                receipt, "BANK_LINE", "old-line", ACCOUNT, Instant.parse("2026-12-18T15:00:00Z")),
                        Money.usd(2500)),
                "test");
        List<InvariantResult> before = invariants.evaluate(ACCOUNT);
        assertThat(result(before, InvariantCode.SUSPENSE_NOT_AGED).status()).isEqualTo(InvariantStatus.PASS);

        ingest.ingest(ACCOUNT, statement(BankFormat.BAI2, null));

        InvariantResult i10 = result(invariants.evaluate(ACCOUNT), InvariantCode.SUSPENSE_NOT_AGED);
        assertThat(i10.status()).isEqualTo(InvariantStatus.FAIL);
        assertThat(i10.offendingRefs()).containsExactly(receipt.toString());
    }
}
