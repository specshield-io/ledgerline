package com.specshield.ledgerline.web;

import static com.specshield.ledgerline.ReconSamples.ACCOUNT;
import static com.specshield.ledgerline.ReconSamples.DAY;
import static com.specshield.ledgerline.ReconSamples.PAYOUT_AT;
import static com.specshield.ledgerline.ReconSamples.PAYOUT_ID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.specshield.ledgerline.ReconSamples;
import com.specshield.ledgerline.application.IngestResult;
import com.specshield.ledgerline.application.JournalStore;
import com.specshield.ledgerline.application.LedgerInvariantService;
import com.specshield.ledgerline.application.LedgerService;
import com.specshield.ledgerline.application.ProcessorSettlementSource;
import com.specshield.ledgerline.application.ProcessorSettlementSource.GeneratedSettlement;
import com.specshield.ledgerline.application.ProcessorSettlementSource.ProcessorActivity;
import com.specshield.ledgerline.application.ProcessorSettlementSource.SettlementRequest;
import com.specshield.ledgerline.application.ReconIngestException;
import com.specshield.ledgerline.application.SettlementIngestService;
import com.specshield.ledgerline.application.SettlementStore;
import com.specshield.ledgerline.domain.Money;
import com.specshield.ledgerline.domain.ledger.EntrySource;
import com.specshield.ledgerline.domain.ledger.InvariantCode;
import com.specshield.ledgerline.domain.ledger.InvariantResult;
import com.specshield.ledgerline.domain.ledger.InvariantStatus;
import com.specshield.ledgerline.domain.ledger.JournalEntry;
import com.specshield.ledgerline.domain.ledger.PostingRules;
import com.specshield.ledgerline.domain.recon.MockPaySettlementCsv;
import com.specshield.ledgerline.domain.recon.PayoutStatus;
import com.specshield.ledgerline.domain.recon.ReportingCategory;
import com.specshield.ledgerline.domain.recon.SettlementLine;
import com.specshield.ledgerline.domain.recon.SettlementPayout;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/** MockPay settlement files from the gated generator through the ingest into V8 and the journal. Synthetic data only. */
@TestPropertySource(properties = "ledgerline.recon.enabled=true")
class SettlementIngestIT extends ApiTestSupport {

    @Autowired
    ProcessorSettlementSource source;

    @Autowired
    SettlementIngestService ingest;

    @Autowired
    SettlementStore settlements;

    @Autowired
    JournalStore journal;

    @Autowired
    LedgerService ledger;

    @Autowired
    LedgerInvariantService invariants;

    GeneratedSettlement example() {
        return source.generate(ReconSamples.exampleSettlement(ACCOUNT));
    }

    private long payoutEntries() {
        return jdbc.queryForObject(
                "select count(*) from journal_entries where entry_type = 'PAYOUT' and payout_id = ?",
                Long.class,
                PAYOUT_ID);
    }

    private List<String> auditKinds() {
        return jdbc.queryForList("select kind from audit_log order by id", String.class);
    }

    private static InvariantResult result(List<InvariantResult> results, InvariantCode code) {
        return results.stream().filter(r -> r.code() == code).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("a settlement file is stored as received, its PAID payout is booked, and I7 and I8 become applicable")
    void ingest() {
        GeneratedSettlement files = example();

        IngestResult result = ingest.ingest(ACCOUNT, DAY, files);

        assertThat(result.outcome()).isEqualTo(IngestResult.Outcome.INGESTED);
        assertThat(result.rows()).isEqualTo(5);
        assertThat(result.entriesPosted()).isEqualTo(1);
        assertThat(count("settlement_files")).isEqualTo(1);
        assertThat(count("settlement_lines")).isEqualTo(5);
        assertThat(count("settlement_payouts")).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                        "select raw_content from settlement_files where id = ?", String.class, result.id()))
                .isEqualTo(files.itemizedCsv());

        List<SettlementLine> expected = MockPaySettlementCsv.parse(
                        ACCOUNT, DAY, files.itemizedFileName(), files.itemizedCsv(), files.balanceCsv())
                .lines();
        assertThat(settlements.linesForFile(result.id()))
                .usingRecursiveFieldByFieldElementComparatorIgnoringFields("id")
                .containsExactlyElementsOf(expected);
        SettlementPayout payout = settlements.payoutsForAccount(ACCOUNT).getFirst();
        assertThat(payout.amountMinor()).isEqualTo(16843);
        assertThat(payout.status()).isEqualTo(PayoutStatus.PAID);
        assertThat(payout.expectedArrivalDate()).isEqualTo(DAY);
        assertThat(payout.effectiveAt()).isEqualTo(PAYOUT_AT);
        assertThat(payout.traceId()).isEqualTo(ReconSamples.TRACE_ID);
        assertThat(payout.descriptor()).isEqualTo("MOCKPAY");
        assertThat(settlements.findPayoutByReferenceToken("PO-7F3A9C21")).contains(payout);
        assertThat(settlements.findPayoutByReferenceToken("PO-00000000")).isEmpty();
        assertThat(settlements.latestEndingBalance(ACCOUNT)).contains(0L);
        assertThat(settlements.latestEndingBalance("mp_acct_0a1b2c3d")).isEmpty();

        JournalEntry entry =
                journal.findBySource("SETTLEMENT_PAYOUT", PAYOUT_ID).orElseThrow();
        assertThat(entry.processorAccountId()).isEqualTo(ACCOUNT);
        assertThat(entry.effectiveAt()).isEqualTo(PAYOUT_AT);
        assertThat(jdbc.queryForObject("select created_by from journal_entries where id = ?", String.class, entry.id()))
                .isEqualTo("recon");
        assertThat(auditKinds()).containsExactly("RECON_FILE_INGESTED");
        assertThat(jdbc.queryForObject("select actor from audit_log", String.class))
                .isEqualTo("recon");

        List<InvariantResult> results = invariants.evaluate(ACCOUNT);
        InvariantResult i7 = result(results, InvariantCode.PROCESSOR_RECEIVABLE_TIES);
        assertThat(i7.status()).isEqualTo(InvariantStatus.FAIL); // no captures were booked for this account
        assertThat(i7.expectedMinor()).isZero();
        assertThat(i7.actualMinor()).isEqualTo(-16843);
        assertThat(result(results, InvariantCode.IN_TRANSIT_TIES).status()).isEqualTo(InvariantStatus.PASS);
        assertThat(result(results, InvariantCode.CASH_TIES_TO_BANK).status()).isEqualTo(InvariantStatus.NOT_APPLICABLE);

        assertThat(settlements.unmatchedPaidPayoutsMinor(ACCOUNT)).isEqualTo(16843);
        ledger.post(
                PostingRules.bankDeposit(
                        new EntrySource(ledger.newEntryId(), "BANK_LINE", "deposit-1", ACCOUNT, PAYOUT_AT),
                        PAYOUT_ID,
                        Money.usd(16843)),
                "test");
        assertThat(settlements.unmatchedPaidPayoutsMinor(ACCOUNT)).isZero();
    }

    @Test
    @DisplayName("the same bytes twice are stored and booked once; the repeat is audited as a duplicate")
    void duplicateBytes() {
        IngestResult first = ingest.ingest(ACCOUNT, DAY, example());

        IngestResult second = ingest.ingest(ACCOUNT, DAY, example());

        assertThat(second.outcome()).isEqualTo(IngestResult.Outcome.DUPLICATE);
        assertThat(second.id()).isEqualTo(first.id());
        assertThat(count("settlement_files")).isEqualTo(1);
        assertThat(count("settlement_lines")).isEqualTo(5);
        assertThat(payoutEntries()).isEqualTo(1);
        assertThat(auditKinds()).containsExactly("RECON_FILE_INGESTED", "RECON_FILE_DUPLICATE_IGNORED");
    }

    @Test
    @DisplayName("a payout booked from a payout notification before the file arrives is not booked again")
    void payoutPostingIdempotent() {
        ledger.post(
                PostingRules.payout(
                        new EntrySource(ledger.newEntryId(), "PAYOUT_NOTIFICATION", PAYOUT_ID, ACCOUNT, PAYOUT_AT),
                        PAYOUT_ID,
                        Money.usd(16843)),
                "test");

        IngestResult result = ingest.ingest(ACCOUNT, DAY, example());

        assertThat(result.entriesPosted()).isZero();
        assertThat(payoutEntries()).isEqualTo(1);
        assertThat(journal.findBySource("SETTLEMENT_PAYOUT", PAYOUT_ID)).isEmpty();
    }

    @Test
    @DisplayName("a later file that reports the same payout keeps the first payout row and books nothing more")
    void samePayoutInAnotherFile() {
        IngestResult first = ingest.ingest(ACCOUNT, DAY, example());
        clock.advance(java.time.Duration.ofMinutes(5));
        List<ProcessorActivity> activity = new ArrayList<>(ReconSamples.exampleActivity());
        // A late charge after the cutoff, unsettled: different bytes, same payout.
        activity.add(ReconSamples.activity(5, ReportingCategory.CHARGE, 5, "2026-12-23T22:30:00Z", 1000, 59, null));
        GeneratedSettlement restated = source.generate(
                new SettlementRequest(ACCOUNT, DAY, 0, activity, List.of(ReconSamples.examplePayout()), Set.of()));

        IngestResult second = ingest.ingest(ACCOUNT, DAY, restated);

        assertThat(second.outcome()).isEqualTo(IngestResult.Outcome.INGESTED);
        assertThat(count("settlement_files")).isEqualTo(2);
        assertThat(count("settlement_payouts")).isEqualTo(1);
        assertThat(jdbc.queryForObject("select file_id::text from settlement_payouts", String.class))
                .isEqualTo(first.id().toString());
        assertThat(payoutEntries()).isEqualTo(1);
        assertThat(settlements.latestEndingBalance(ACCOUNT)).contains(941L);
    }

    @Test
    @DisplayName("a file whose balance summary does not tie is rejected and nothing is stored")
    void rejected() {
        GeneratedSettlement good = example();
        GeneratedSettlement bad = new GeneratedSettlement(
                good.itemizedFileName(),
                good.itemizedCsv(),
                good.balanceCsv().replace("payouts,usd,Total payouts,168.43", "payouts,usd,Total payouts,168.42"));

        assertThatThrownBy(() -> ingest.ingest(ACCOUNT, DAY, bad))
                .isInstanceOf(ReconIngestException.class)
                .hasMessageContaining("balance identity broken");
        assertThat(count("settlement_files")).isZero();
        assertThat(count("journal_entries")).isZero();
        assertThat(count("audit_log")).isZero();
    }
}
