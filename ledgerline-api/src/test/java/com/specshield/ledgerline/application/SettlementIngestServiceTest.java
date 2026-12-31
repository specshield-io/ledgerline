package com.specshield.ledgerline.application;

import static com.specshield.ledgerline.ReconSamples.ACCOUNT;
import static com.specshield.ledgerline.ReconSamples.DAY;
import static com.specshield.ledgerline.ReconSamples.PAYOUT_AT;
import static com.specshield.ledgerline.ReconSamples.PAYOUT_ID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.specshield.ledgerline.ReconSamples;
import com.specshield.ledgerline.application.ProcessorSettlementSource.GeneratedSettlement;
import com.specshield.ledgerline.application.ProcessorSettlementSource.ProcessorActivity;
import com.specshield.ledgerline.application.ProcessorSettlementSource.SettlementRequest;
import com.specshield.ledgerline.domain.Money;
import com.specshield.ledgerline.domain.OrderIds;
import com.specshield.ledgerline.domain.ledger.AccountCode;
import com.specshield.ledgerline.domain.ledger.EntrySource;
import com.specshield.ledgerline.domain.ledger.EntryType;
import com.specshield.ledgerline.domain.ledger.FeeSchedule;
import com.specshield.ledgerline.domain.ledger.JournalEntry;
import com.specshield.ledgerline.domain.ledger.JournalLine;
import com.specshield.ledgerline.domain.ledger.PostingRules;
import com.specshield.ledgerline.domain.recon.PayoutStatus;
import com.specshield.ledgerline.domain.recon.ReportingCategory;
import com.specshield.ledgerline.domain.recon.SettlementFile;
import com.specshield.ledgerline.domain.recon.SettlementPayout;
import com.specshield.ledgerline.mockpay.MockPaySettlementFileGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class SettlementIngestServiceTest {

    static final Instant NOW = Instant.parse("2026-12-24T06:30:00Z");
    static final UUID FILE_ID = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-00000000f11e");

    final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    final InMemory.Journal journal = new InMemory.Journal();
    final InMemory.Audit auditRows = new InMemory.Audit();
    final SettlementStore store = mock(SettlementStore.class);
    final LedgerService ledger = new LedgerService(
            journal,
            new LedgerProperties("mp_acct_live", 290, 30),
            FeeSchedule.DEFAULT,
            new OrderIds(clock, new SplittableRandom(11)),
            clock);
    final SettlementIngestService service = new SettlementIngestService(
            store,
            journal,
            ledger,
            new ReconAudit(auditRows, clock, JsonMapper.builder().build()),
            ReconSamples.calendar(),
            ReconSamples.properties(),
            clock);
    final MockPaySettlementFileGenerator generator = new MockPaySettlementFileGenerator(ReconSamples.calendar());

    GeneratedSettlement example() {
        return generator.generate(ReconSamples.exampleSettlement(ACCOUNT));
    }

    @Test
    @DisplayName("a new file is stored with its payouts, each PAID payout is booked once, and the ingest is audited")
    void ingest() {
        GeneratedSettlement files = example();
        when(store.insertFile(any(), anyList(), anyString(), anyString(), anyString(), any()))
                .thenReturn(FILE_ID);

        IngestResult result = service.ingest(ACCOUNT, DAY, files);

        assertThat(result).isEqualTo(new IngestResult(IngestResult.Outcome.INGESTED, FILE_ID, 5, 1, null));
        String sha = ReconAudit.sha256(files.itemizedCsv());
        ArgumentCaptor<SettlementFile> file = ArgumentCaptor.captor();
        ArgumentCaptor<List<SettlementPayout>> payouts = ArgumentCaptor.captor();
        verify(store)
                .insertFile(
                        file.capture(),
                        payouts.capture(),
                        eq(files.itemizedCsv()),
                        eq(files.balanceCsv()),
                        eq(sha),
                        eq(NOW));
        assertThat(file.getValue().processorAccountId()).isEqualTo(ACCOUNT);
        assertThat(file.getValue().businessDate()).isEqualTo(DAY);
        assertThat(file.getValue().fileName()).isEqualTo(files.itemizedFileName());
        assertThat(file.getValue().lines()).hasSize(5);
        assertThat(payouts.getValue()).singleElement().satisfies(p -> {
            assertThat(p.payoutId()).isEqualTo(PAYOUT_ID);
            assertThat(p.status()).isEqualTo(PayoutStatus.PAID);
            assertThat(p.expectedArrivalDate()).isEqualTo(DAY);
        });

        JournalEntry payout = journal.entries().getFirst();
        assertThat(journal.entries()).hasSize(1);
        assertThat(payout.type()).isEqualTo(EntryType.PAYOUT);
        assertThat(payout.sourceType()).isEqualTo("SETTLEMENT_PAYOUT");
        assertThat(payout.sourceId()).isEqualTo(PAYOUT_ID);
        assertThat(payout.payoutId()).isEqualTo(PAYOUT_ID);
        assertThat(payout.processorAccountId()).isEqualTo(ACCOUNT);
        assertThat(payout.effectiveAt()).isEqualTo(PAYOUT_AT);
        assertThat(payout.lines())
                .containsExactly(
                        JournalLine.debit(AccountCode.CASH_IN_TRANSIT, Money.usd(16843)),
                        JournalLine.credit(AccountCode.PROCESSOR_RECEIVABLE, Money.usd(16843)));
        assertThat(journal.rows.getFirst().createdBy()).isEqualTo("recon");

        AuditRecord audit = auditRows.records.getFirst();
        assertThat(auditRows.records).hasSize(1);
        assertThat(audit.kind()).isEqualTo("RECON_FILE_INGESTED");
        assertThat(audit.actor()).isEqualTo("recon");
        assertThat(audit.orderId()).isNull();
        assertThat(audit.createdAt()).isEqualTo(NOW);
        assertThat(audit.detailJson())
                .isEqualTo("{\"fileName\":\"mockpay_settlement_mp_acct_7f3a9c21_20261224.csv\",\"sha256\":\"" + sha
                        + "\",\"rows\":5,\"payouts\":1}");
    }

    @Test
    @DisplayName("the same bytes again are not stored or booked: the duplicate is audited and the first file returned")
    void duplicate() {
        GeneratedSettlement files = example();
        String sha = ReconAudit.sha256(files.itemizedCsv());
        when(store.findFileIdBySha(sha)).thenReturn(Optional.of(FILE_ID));

        IngestResult result = service.ingest(ACCOUNT, DAY, files);

        assertThat(result).isEqualTo(new IngestResult(IngestResult.Outcome.DUPLICATE, FILE_ID, 0, 0, null));
        verify(store, never()).insertFile(any(), anyList(), anyString(), anyString(), anyString(), any());
        assertThat(journal.entries()).isEmpty();
        assertThat(auditRows.records).singleElement().satisfies(a -> {
            assertThat(a.kind()).isEqualTo("RECON_FILE_DUPLICATE_IGNORED");
            assertThat(a.actor()).isEqualTo("recon");
            assertThat(a.detailJson())
                    .isEqualTo("{\"fileName\":\"mockpay_settlement_mp_acct_7f3a9c21_20261224.csv\",\"sha256\":\"" + sha
                            + "\"}");
        });
    }

    @Test
    @DisplayName("a payout already booked from a payout notification is not booked again")
    void payoutAlreadyBooked() {
        ledger.post(
                PostingRules.payout(
                        new EntrySource(ledger.newEntryId(), "PAYOUT_NOTIFICATION", PAYOUT_ID, ACCOUNT, PAYOUT_AT),
                        PAYOUT_ID,
                        Money.usd(16843)),
                "test");

        IngestResult result = service.ingest(ACCOUNT, DAY, example());

        assertThat(result.entriesPosted()).isZero();
        assertThat(journal.entries())
                .singleElement()
                .extracting(JournalEntry::sourceType)
                .isEqualTo("PAYOUT_NOTIFICATION");
    }

    @Test
    @DisplayName("an entry of another type for the payout, such as its bank deposit, does not stop the payout booking")
    void otherEntryTypeForPayout() {
        ledger.post(
                PostingRules.bankDeposit(
                        new EntrySource(ledger.newEntryId(), "BANK_LINE", "line-1", ACCOUNT, PAYOUT_AT),
                        PAYOUT_ID,
                        Money.usd(16843)),
                "test");

        IngestResult result = service.ingest(ACCOUNT, DAY, example());

        assertThat(result.entriesPosted()).isEqualTo(1);
        assertThat(journal.entries())
                .extracting(JournalEntry::type)
                .containsExactly(EntryType.BANK_DEPOSIT, EntryType.PAYOUT);
    }

    @Test
    @DisplayName("a FAILED payout (named by a payout_reversal row) is stored but not booked")
    void failedPayout() {
        List<ProcessorActivity> activity = new ArrayList<>(ReconSamples.exampleActivity());
        activity.add(new ProcessorActivity(
                "txn_7f3a9c210000000000000009",
                ReportingCategory.PAYOUT_REVERSAL,
                null,
                null,
                16843,
                0,
                Instant.parse("2026-12-23T23:00:00Z"),
                null,
                PAYOUT_ID,
                "MOCKPAY PAYOUT REVERSAL"));
        GeneratedSettlement files = generator.generate(
                new SettlementRequest(ACCOUNT, DAY, 0, activity, List.of(ReconSamples.examplePayout()), Set.of()));

        IngestResult result = service.ingest(ACCOUNT, DAY, files);

        assertThat(result.entriesPosted()).isZero();
        assertThat(result.rows()).isEqualTo(6);
        assertThat(journal.entries()).isEmpty();
        ArgumentCaptor<List<SettlementPayout>> payouts = ArgumentCaptor.captor();
        verify(store).insertFile(any(), payouts.capture(), anyString(), anyString(), anyString(), any());
        assertThat(payouts.getValue())
                .singleElement()
                .extracting(SettlementPayout::status)
                .isEqualTo(PayoutStatus.FAILED);
    }

    @Test
    @DisplayName("a balance summary that does not tie is rejected with the parser's message, and nothing is stored")
    void brokenBalance() {
        GeneratedSettlement good = example();
        GeneratedSettlement files = new GeneratedSettlement(
                good.itemizedFileName(),
                good.itemizedCsv(),
                good.balanceCsv()
                        .replace(
                                "ending_balance,usd,Ending balance (2026-12-24),0.00",
                                "ending_balance,usd,Ending balance (2026-12-24),0.01"));

        assertThatThrownBy(() -> service.ingest(ACCOUNT, DAY, files))
                .isInstanceOf(ReconIngestException.class)
                .hasMessageContaining("balance identity broken");
        verify(store, never()).insertFile(any(), anyList(), anyString(), anyString(), anyString(), any());
        assertThat(auditRows.records).isEmpty();
        assertThat(journal.entries()).isEmpty();
    }

    @Test
    @DisplayName("a payout row whose id has no reference token is rejected")
    void badPayoutId() {
        GeneratedSettlement good = example();
        GeneratedSettlement files = new GeneratedSettlement(
                good.itemizedFileName(), good.itemizedCsv().replace(PAYOUT_ID, "po_7f3a"), good.balanceCsv());

        assertThatThrownBy(() -> service.ingest(ACCOUNT, DAY, files))
                .isInstanceOf(ReconIngestException.class)
                .hasMessageContaining("payout id must be po_");
        verify(store, never()).insertFile(any(), anyList(), anyString(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("file digests are the lowercase hex SHA-256 of the UTF-8 bytes")
    void sha256() {
        assertThat(ReconAudit.sha256("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }
}
