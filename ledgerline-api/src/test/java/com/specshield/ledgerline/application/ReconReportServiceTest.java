package com.specshield.ledgerline.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.specshield.ledgerline.ReconSamples;
import com.specshield.ledgerline.application.BankStatementStore.StatementHeader;
import com.specshield.ledgerline.application.BreakStore.BreakFilter;
import com.specshield.ledgerline.application.BreakStore.Proposal;
import com.specshield.ledgerline.application.BreakStore.StoredBreak;
import com.specshield.ledgerline.application.ReconRunStore.ReconRun;
import com.specshield.ledgerline.application.ReconRunStore.RunStatus;
import com.specshield.ledgerline.application.ReconRunStore.Signoff;
import com.specshield.ledgerline.application.SettlementStore.FileHeader;
import com.specshield.ledgerline.domain.Money;
import com.specshield.ledgerline.domain.ledger.AccountCode;
import com.specshield.ledgerline.domain.ledger.EntrySource;
import com.specshield.ledgerline.domain.ledger.EntryType;
import com.specshield.ledgerline.domain.ledger.InvariantCode;
import com.specshield.ledgerline.domain.ledger.InvariantResult;
import com.specshield.ledgerline.domain.ledger.InvariantStatus;
import com.specshield.ledgerline.domain.ledger.PostingRules;
import com.specshield.ledgerline.domain.recon.BankFormat;
import com.specshield.ledgerline.domain.recon.BreakLayer;
import com.specshield.ledgerline.domain.recon.BreakStatus;
import com.specshield.ledgerline.domain.recon.BreakType;
import com.specshield.ledgerline.domain.recon.FourEyesViolationException;
import com.specshield.ledgerline.domain.recon.MatchCandidate;
import com.specshield.ledgerline.domain.recon.MatchResult;
import com.specshield.ledgerline.domain.recon.MatchRule;
import com.specshield.ledgerline.domain.recon.PayoutStatus;
import com.specshield.ledgerline.domain.recon.ReconcilingItem;
import com.specshield.ledgerline.domain.recon.ReportDocument;
import com.specshield.ledgerline.domain.recon.ReportingCategory;
import com.specshield.ledgerline.domain.recon.ResolutionCode;
import com.specshield.ledgerline.domain.recon.SettlementBalanceSummary;
import com.specshield.ledgerline.domain.recon.SettlementLine;
import com.specshield.ledgerline.domain.recon.SettlementPayout;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class ReconReportServiceTest {

    static final Instant NOW = Instant.parse("2026-12-28T15:00:00Z");
    static final Instant OPENED = Instant.parse("2026-12-22T09:00:00Z");
    static final UUID RUN = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-000000000b01");
    static final UUID FILE = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-000000000b02");
    static final UUID STATEMENT = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-000000000b03");
    static final String ACCT = "mp_acct_0a1b2c3d";
    static final LocalDate DAY = ReconSamples.DAY;

    final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    final InMemory.Journal journal = new InMemory.Journal();
    final InMemory.Audit auditRows = new InMemory.Audit();
    final ReconRunStore runs = mock(ReconRunStore.class);
    final BreakStore breaks = mock(BreakStore.class);
    final SettlementStore settlements = mock(SettlementStore.class);
    final BankStatementStore statements = mock(BankStatementStore.class);
    final LedgerQueries ledger = mock(LedgerQueries.class);
    final LedgerInvariantService invariants = mock(LedgerInvariantService.class);
    final ReconQueryService queries = mock(ReconQueryService.class);
    final ReconReportService service = new ReconReportService(
            runs,
            breaks,
            settlements,
            statements,
            journal,
            ledger,
            invariants,
            queries,
            new ReconAudit(auditRows, clock, JsonMapper.builder().build()),
            ReconSamples.calendar(),
            ReconSamples.properties(),
            clock);

    static ReconRun run(RunStatus status, UUID file, UUID statement) {
        return new ReconRun(
                RUN,
                "bad-day",
                ACCT,
                DAY,
                status,
                NOW,
                NOW,
                "recon:bad-day",
                file,
                statement,
                Map.of("autoMatchRateCountBps", 7916L, "autoMatchRateValueBps", 8262L),
                null);
    }

    static StoredBreak stored(
            long id,
            BreakLayer layer,
            BreakType type,
            BreakStatus status,
            String paymentId,
            String payoutId,
            Long bankLineId,
            Long expected,
            Long actual,
            Map<String, Long> effects,
            ResolutionCode code,
            Instant resolvedAt) {
        return new StoredBreak(
                id,
                RUN,
                layer,
                type,
                type.defaultSeverity(),
                status,
                type.owner(),
                null,
                paymentId,
                payoutId,
                null,
                null,
                bankLineId,
                expected,
                actual,
                effects,
                OPENED,
                null,
                Instant.parse("2026-12-24T23:59:59Z"),
                null,
                List.<MatchCandidate>of(),
                List.of(),
                code,
                resolvedAt,
                0);
    }

    static SettlementLine line(long id, String txn, ReportingCategory category, String payoutId, long net) {
        return new SettlementLine(
                id, (int) id, txn, payoutId, null, category, null, null, net, 0, net, NOW, DAY, "d", null, null);
    }

    static SettlementPayout payout(String id, PayoutStatus status) {
        return new SettlementPayout(id, NOW, DAY, 100, status, null, "PO-X", "MOCKPAY");
    }

    static MatchResult match(BreakLayer layer, MatchRule rule, long amount) {
        return new MatchResult(layer, rule, null, null, null, null, amount, 100, Map.of());
    }

    static InvariantResult result(InvariantCode code, InvariantStatus status, Long expected, Long actual) {
        return new InvariantResult(code, status, expected, actual, "d", List.of());
    }

    void fullRun() {
        when(runs.findRun(RUN)).thenReturn(Optional.of(run(RunStatus.COMPLETED, FILE, STATEMENT)));
        when(settlements.fileHeader(FILE))
                .thenReturn(Optional.of(
                        new FileHeader("s.csv", "ab".repeat(32), NOW, new SettlementBalanceSummary(0, 500, 400, 100))));
        when(statements.statementHeader(STATEMENT))
                .thenReturn(Optional.of(
                        new StatementHeader("b.bai2", BankFormat.BAI2, "000123456789", DAY, 2, "cd".repeat(32), NOW)));
        when(invariants.evaluate(ACCT))
                .thenReturn(List.of(
                        result(InvariantCode.ENTRY_BALANCED, InvariantStatus.PASS, 0L, 0L),
                        result(InvariantCode.PROCESSOR_RECEIVABLE_TIES, InvariantStatus.PASS, 100L, 100L),
                        result(InvariantCode.IN_TRANSIT_TIES, InvariantStatus.NOT_APPLICABLE, null, null),
                        result(InvariantCode.CASH_TIES_TO_BANK, InvariantStatus.FAIL, 500L, 400L),
                        result(InvariantCode.SUSPENSE_NOT_AGED, InvariantStatus.PASS, 0L, 0L)));
        when(ledger.trialBalance(ACCT))
                .thenReturn(List.of(
                        new LedgerQueries.TrialBalanceRow("1000", "Cash", "ASSET", "D", 400, 0, 400),
                        new LedgerQueries.TrialBalanceRow("1100", "Receivable", "ASSET", "D", 110, 0, 110)));
        when(breaks.openEffectsByAccount(ACCT)).thenReturn(Map.of("1100", -10L));
        when(breaks.findByRun(RUN, BreakFilter.ANY))
                .thenReturn(List.of(
                        stored(
                                1,
                                BreakLayer.L1,
                                BreakType.FEE_MISMATCH,
                                BreakStatus.OPEN,
                                "mp_1",
                                "po_a",
                                null,
                                175L,
                                186L,
                                Map.of("1100", -11L),
                                null,
                                null),
                        stored(
                                2,
                                BreakLayer.L1,
                                BreakType.FEE_MISMATCH,
                                BreakStatus.RESOLVED,
                                "mp_2",
                                null,
                                null,
                                10L,
                                11L,
                                Map.of("1100", 1L),
                                ResolutionCode.PSP_ERROR_CLAIMED,
                                NOW),
                        stored(
                                3,
                                BreakLayer.L1,
                                BreakType.AMOUNT_MISMATCH,
                                BreakStatus.WRITTEN_OFF,
                                "mp_3",
                                null,
                                null,
                                100L,
                                95L,
                                Map.of("1100", -5L),
                                ResolutionCode.WRITE_OFF,
                                NOW),
                        stored(
                                4,
                                BreakLayer.L2,
                                BreakType.UNEXPECTED_BANK_DEBIT,
                                BreakStatus.INVESTIGATING,
                                null,
                                null,
                                7L,
                                null,
                                3500L,
                                Map.of("1000", -3500L),
                                null,
                                null),
                        stored(
                                5,
                                BreakLayer.L2,
                                BreakType.PAYOUT_IN_TRANSIT,
                                BreakStatus.AUTO_CLEARED,
                                null,
                                "po_h",
                                null,
                                900L,
                                null,
                                Map.of(),
                                ResolutionCode.MATCHED_LATE,
                                NOW),
                        stored(
                                6,
                                BreakLayer.L3,
                                BreakType.CASH_VARIANCE,
                                BreakStatus.OPEN,
                                null,
                                null,
                                null,
                                500L,
                                400L,
                                Map.of(),
                                null,
                                null)));
        when(runs.findMatches(RUN))
                .thenReturn(List.of(
                        match(BreakLayer.L1, MatchRule.R1, -200),
                        match(BreakLayer.L1, MatchRule.R1, 300),
                        match(BreakLayer.L2, MatchRule.R2, 1000),
                        match(BreakLayer.L2, MatchRule.R4, 50),
                        match(BreakLayer.L2, MatchRule.R3, 9999),
                        match(BreakLayer.L2, MatchRule.MANUAL, 70),
                        match(BreakLayer.L1, MatchRule.MANUAL, 1)));
        when(settlements.linesForFile(FILE))
                .thenReturn(List.of(
                        line(1, "txn_1", ReportingCategory.CHARGE, "po_a", 300),
                        line(2, "txn_1", ReportingCategory.CHARGE, "po_a", 300),
                        line(3, "txn_2", ReportingCategory.REFUND, "po_a", -200),
                        line(4, "txn_3", ReportingCategory.FEE, "po_a", -5),
                        line(5, "txn_4", ReportingCategory.PAYOUT, "po_a", -95),
                        line(6, "txn_5", ReportingCategory.PAYOUT, "po_c", -1)));
        when(settlements.payoutsForAccount(ACCT))
                .thenReturn(List.of(
                        payout("po_a", PayoutStatus.PAID),
                        payout("po_b", PayoutStatus.PAID),
                        payout("po_c", PayoutStatus.FAILED)));
        when(queries.reconcilingItems(any()))
                .thenReturn(List.of(new ReconcilingItem("CAPTURED_AFTER_CUTOFF", "mp_9", 941, DAY.plusDays(4))));
        UUID receipt = UUID.nameUUIDFromBytes("receipt".getBytes());
        journal.insertIfAbsent(
                PostingRules.unidentifiedReceipt(
                        new EntrySource(receipt, "BANK_LINE", "42", ACCT, Instant.parse("2026-12-24T00:00:00Z")),
                        Money.usd(25_000)),
                "recon",
                NOW);
        UUID writeOff = UUID.nameUUIDFromBytes("write-off".getBytes());
        journal.insertIfAbsent(
                PostingRules.writeOff(
                        new EntrySource(writeOff, "RECON_BREAK", "3:WRITE_OFF", ACCT, NOW),
                        AccountCode.PROCESSOR_RECEIVABLE,
                        -5),
                "operator:b",
                NOW);
        when(breaks.findProposal(3))
                .thenReturn(Optional.of(new Proposal(
                        ResolutionCode.WRITE_OFF, "why", "operator:a", NOW, null, "operator:b", NOW, writeOff)));
        when(breaks.findProposal(2))
                .thenReturn(Optional.of(new Proposal(
                        ResolutionCode.PSP_ERROR_CLAIMED, "claim", "operator:a", NOW, null, null, null, null)));
        when(breaks.findProposal(4))
                .thenReturn(Optional.of(new Proposal(
                        ResolutionCode.BOOKED_ADJUSTMENT,
                        "fee",
                        "operator:a",
                        NOW,
                        null,
                        null,
                        null,
                        UUID.randomUUID())));
        when(runs.findSignoff(RUN)).thenReturn(Optional.of(new Signoff("operator:a", NOW, null, null, null)));
    }

    @Test
    @DisplayName("the report proves the clearing accounts, counts matches per layer and ages the open breaks")
    void build() {
        fullRun();

        ReconReport report = service.build(RUN);

        ReportDocument.ReportHeader h = report.header();
        assertThat(h.runId()).isEqualTo(RUN);
        assertThat(h.scenario()).isEqualTo("bad-day");
        assertThat(h.processorAccountId()).isEqualTo(ACCT);
        assertThat(h.businessDate()).isEqualTo(DAY);
        assertThat(h.status()).isEqualTo("COMPLETED");
        assertThat(h.generatedAt()).isEqualTo(NOW);
        assertThat(h.settlementFile()).isEqualTo(new ReportDocument.ReportFileRef("s.csv", "ab".repeat(32), NOW));
        assertThat(h.bankFile())
                .isEqualTo(new ReportDocument.ReportBankFileRef(
                        "b.bai2", BankFormat.BAI2, "000123456789", DAY, 2, "cd".repeat(32), NOW));

        assertThat(report.proofs())
                .containsExactly(
                        new ReportDocument.ReportProof(
                                "1100", "Receivable", 110, "MockPay ending balance", 100L, -10, 2, 0L),
                        new ReportDocument.ReportProof(
                                "1010", "1010", 0, "PAID payouts not yet at the bank", null, 0, 0, null),
                        new ReportDocument.ReportProof(
                                "1000", "Cash", 400, "Bank closing ledger balance", 500L, 0, 1, -100L));
        assertThat(report.processorRollForward())
                .isEqualTo(new ReportDocument.ReportRollForward(0, 500, 400, 100, true));
        assertThat(report.matchResults())
                .containsExactly(
                        new ReportDocument.ReportLayerResult(BreakLayer.L1, 2, 2, 500, 1, 1, 11),
                        new ReportDocument.ReportLayerResult(BreakLayer.L2, 1, 2, 1050, 1, 1, 3500),
                        new ReportDocument.ReportLayerResult(BreakLayer.L3, 3, 2, 0, 0, 1, 100));
        assertThat(report.autoMatchRateCountBps()).isEqualTo(7916);
        assertThat(report.autoMatchRateValueBps()).isEqualTo(8262);
        assertThat(report.breaksByTypeAndAge())
                .containsExactly(
                        new ReportDocument.ReportAgingRow(BreakType.FEE_MISMATCH, 0, 1, 0, 0, 0),
                        new ReportDocument.ReportAgingRow(BreakType.UNEXPECTED_BANK_DEBIT, 0, 1, 0, 0, 0),
                        new ReportDocument.ReportAgingRow(BreakType.CASH_VARIANCE, 0, 1, 0, 0, 0));
        assertThat(report.reconcilingItems())
                .containsExactly(
                        new ReportDocument.ReportItem("CAPTURED_AFTER_CUTOFF", "mp_9", 941, DAY.plusDays(4)),
                        new ReportDocument.ReportItem("CLAIM_OUTSTANDING", "break 2", 1, null),
                        new ReportDocument.ReportItem(
                                "SUSPENSE", "bank line 42", 25_000, LocalDate.parse("2026-12-29")));
        assertThat(report.topOpenBreaks())
                .extracting(ReportDocument.ReportOpenBreak::id)
                .containsExactly(4L, 6L, 1L);
        ReportDocument.ReportOpenBreak top = report.topOpenBreaks().getFirst();
        assertThat(top.ref()).isEqualTo("bank line 7");
        assertThat(top.amountMinor()).isEqualTo(3500);
        assertThat(top.ageBusinessDays()).isEqualTo(3); // Tue 12-22 to Mon 12-28, 12-25 a holiday
        assertThat(report.topOpenBreaks().get(1).ref()).isNull();
        assertThat(report.topOpenBreaks().get(2).ref()).isEqualTo("mp_1");
        assertThat(report.adjustments()).hasSize(2);
        ReportDocument.ReportAdjustment writeOff = report.adjustments().getFirst();
        assertThat(writeOff.breakId()).isEqualTo(3);
        assertThat(writeOff.resolutionCode()).isEqualTo(ResolutionCode.WRITE_OFF);
        assertThat(writeOff.entryType()).isEqualTo(EntryType.WRITE_OFF);
        assertThat(writeOff.amountMinor()).isEqualTo(5);
        assertThat(writeOff.approvedBy()).isEqualTo("operator:b");
        ReportDocument.ReportAdjustment missing = report.adjustments().get(1);
        assertThat(missing.entryType()).isNull();
        assertThat(missing.amountMinor()).isZero();
        assertThat(report.invariants()).hasSize(5);
        assertThat(report.signOff())
                .isEqualTo(new ReportDocument.ReportSignOff("operator:a", NOW, null, null, null, false));
        assertThat(report.toDocument().header()).isEqualTo(h);
    }

    @Test
    @DisplayName("a run without files has no file references, roll-forward or outside figures")
    void withoutFiles() {
        when(runs.findRun(RUN)).thenReturn(Optional.of(run(RunStatus.COMPLETED, null, null)));

        ReconReport report = service.build(RUN);

        assertThat(report.header().settlementFile()).isNull();
        assertThat(report.header().bankFile()).isNull();
        assertThat(report.processorRollForward()).isNull();
        assertThat(report.proofs())
                .allSatisfy(p -> assertThat(p.unexplainedMinor()).isNull());
        assertThat(report.matchResults())
                .allSatisfy(l -> assertThat(l.eligibleCount()).isZero());
        assertThat(report.signOff().locked()).isFalse();
        assertThat(report.autoMatchRateCountBps()).isEqualTo(7916);
        verify(settlements, never()).linesForFile(any());
        assertThatThrownBy(() -> service.build(UUID.randomUUID())).isInstanceOf(ReconRunNotFoundException.class);
    }

    @Test
    @DisplayName("Markdown is rendered live until reviewed, then served verbatim")
    void markdown() {
        fullRun();

        assertThat(service.markdown(RUN))
                .startsWith("# Ledgerline daily reconciliation — " + ACCT + " — business date 2026-12-24")
                .contains("Not reviewed yet");
        when(runs.reportMarkdown(RUN)).thenReturn(Optional.of("frozen text\n"));
        assertThat(service.markdown(RUN)).isEqualTo("frozen text\n");
        assertThatThrownBy(() -> service.markdown(UUID.randomUUID())).isInstanceOf(ReconRunNotFoundException.class);
    }

    @Test
    @DisplayName("the CSV has one row per break with its proposer and approver")
    void csv() {
        fullRun();

        List<String> rows = service.csv(RUN).lines().toList();

        assertThat(rows).hasSize(7);
        assertThat(rows.get(3))
                .isEqualTo("3,L1,AMOUNT_MISMATCH,SEV2,WRITTEN_OFF,ENGINEERING,,mp_3,,1.00,0.95,0.05,"
                        + "2026-12-22T09:00:00Z,3,2-3,2026-12-24T23:59:59Z,WRITE_OFF,operator:a,operator:b");
        assertThat(rows.get(1))
                .startsWith("1,L1,FEE_MISMATCH,SEV3,OPEN,ACCOUNTING,,mp_1,po_a,1.75,1.86,0.11,")
                .endsWith(",3,2-3,2026-12-24T23:59:59Z,,,");
        assertThatThrownBy(() -> service.csv(UUID.randomUUID())).isInstanceOf(ReconRunNotFoundException.class);
    }

    @Test
    @DisplayName("prepare needs a COMPLETED, unprepared run and is audited")
    void prepare() {
        when(runs.findRun(RUN)).thenReturn(Optional.of(run(RunStatus.RUNNING, null, null)));
        assertThatThrownBy(() -> service.prepare(RUN, "operator:a"))
                .isInstanceOf(ReconSignoffInvalidException.class)
                .hasMessageContaining("is RUNNING");

        when(runs.findRun(RUN)).thenReturn(Optional.of(run(RunStatus.COMPLETED, null, null)));
        when(runs.findSignoff(RUN)).thenReturn(Optional.of(new Signoff("operator:x", NOW, null, null, null)));
        assertThatThrownBy(() -> service.prepare(RUN, "operator:a"))
                .isInstanceOf(ReconSignoffInvalidException.class)
                .hasMessage("the report was already prepared by operator:x");

        when(runs.findSignoff(RUN)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.prepare(RUN, "operator:a"))
                .isInstanceOf(ReconSignoffInvalidException.class)
                .hasMessageContaining("changed");
        assertThat(auditRows.records).isEmpty();

        when(runs.prepare(RUN, "operator:a", NOW)).thenReturn(true);
        service.prepare(RUN, "operator:a");
        assertThat(auditRows.records).singleElement().satisfies(a -> {
            assertThat(a.kind()).isEqualTo("RECON_REPORT_PREPARED");
            assertThat(a.actor()).isEqualTo("operator:a");
            assertThat(a.detailJson()).isEqualTo("{\"runId\":\"" + RUN + "\",\"processorAccountId\":\"" + ACCT + "\"}");
        });
    }

    @Test
    @DisplayName("review freezes the signed Markdown with its SHA-256, by someone other than the preparer")
    void review() {
        fullRun();
        when(runs.findSignoff(RUN)).thenReturn(Optional.of(new Signoff(null, null, null, null, null)));
        assertThatThrownBy(() -> service.review(RUN, "operator:b"))
                .isInstanceOf(ReconSignoffInvalidException.class)
                .hasMessage("the report has not been prepared yet");
        when(runs.findSignoff(RUN))
                .thenReturn(Optional.of(new Signoff("operator:a", NOW, "operator:c", NOW, "ff".repeat(32))));
        assertThatThrownBy(() -> service.review(RUN, "operator:b"))
                .isInstanceOf(ReconSignoffInvalidException.class)
                .hasMessage("the report was already reviewed by operator:c");
        when(runs.findSignoff(RUN)).thenReturn(Optional.of(new Signoff("operator:a", NOW, null, null, null)));
        assertThatThrownBy(() -> service.review(RUN, "operator:a"))
                .isInstanceOf(FourEyesViolationException.class)
                .hasMessage("reviewer must differ from preparer");
        assertThatThrownBy(() -> service.review(RUN, "operator:b"))
                .isInstanceOf(ReconSignoffInvalidException.class)
                .hasMessageContaining("changed");

        when(runs.review(eq(RUN), eq("operator:b"), eq(NOW), anyString(), anyString()))
                .thenReturn(true);
        service.review(RUN, "operator:b");

        ArgumentCaptor<String> markdown = ArgumentCaptor.captor();
        ArgumentCaptor<String> sha = ArgumentCaptor.captor();
        verify(runs, org.mockito.Mockito.times(2))
                .review(eq(RUN), eq("operator:b"), eq(NOW), markdown.capture(), sha.capture());
        assertThat(markdown.getValue())
                .contains("| Preparer | operator:a | 2026-12-28T15:00:00Z |")
                .contains("| Reviewer | operator:b | 2026-12-28T15:00:00Z |")
                .contains("Reviewed: this text is frozen.");
        assertThat(sha.getValue()).isEqualTo(ReconAudit.sha256(markdown.getValue()));
        assertThat(auditRows.records).singleElement().satisfies(a -> {
            assertThat(a.kind()).isEqualTo("RECON_REPORT_REVIEWED");
            assertThat(a.actor()).isEqualTo("operator:b");
            assertThat(a.detailJson()).endsWith("\"sha256\":\"" + sha.getValue() + "\"}");
        });
    }

    @Test
    @DisplayName("the locked SHA-256 comes from the sign-off; breaks and claims explain effects")
    void helpers() {
        when(runs.findSignoff(RUN)).thenReturn(Optional.of(new Signoff("a", NOW, "b", NOW, "ee".repeat(32))));
        assertThat(service.lockedSha256(RUN)).contains("ee".repeat(32));
        when(runs.findSignoff(RUN)).thenReturn(Optional.empty());
        assertThat(service.lockedSha256(RUN)).isEmpty();
        assertThat(ReconReportService.identityHolds(
                        new FileHeader("f", "s", NOW, new SettlementBalanceSummary(1, 2, 3, 0))))
                .isTrue();
        assertThat(ReconReportService.explains(stored(
                        1,
                        BreakLayer.L1,
                        BreakType.FEE_MISMATCH,
                        BreakStatus.RESOLVED,
                        null,
                        null,
                        null,
                        1L,
                        2L,
                        Map.of(),
                        ResolutionCode.DUPLICATE_IGNORED,
                        NOW)))
                .isFalse();
        assertThat(ReconReportService.explains(stored(
                        1,
                        BreakLayer.L1,
                        BreakType.FEE_MISMATCH,
                        BreakStatus.RESOLVED,
                        null,
                        null,
                        null,
                        1L,
                        2L,
                        Map.of(),
                        null,
                        NOW)))
                .isFalse();
        assertThat(ReconReportService.explains(stored(
                        1,
                        BreakLayer.L1,
                        BreakType.FEE_MISMATCH,
                        BreakStatus.WRITTEN_OFF,
                        null,
                        null,
                        null,
                        1L,
                        2L,
                        Map.of(),
                        ResolutionCode.PSP_ERROR_CLAIMED,
                        NOW)))
                .isFalse();
        verify(runs, never()).prepare(any(), any(), any());
    }
}
