package com.specshield.ledgerline.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.specshield.ledgerline.ReconSamples;
import com.specshield.ledgerline.application.BreakStore.BreakFilter;
import com.specshield.ledgerline.application.BreakStore.Proposal;
import com.specshield.ledgerline.application.BreakStore.StoredBreak;
import com.specshield.ledgerline.application.ReconRunStore.ReconRun;
import com.specshield.ledgerline.application.ReconRunStore.RunStatus;
import com.specshield.ledgerline.domain.Money;
import com.specshield.ledgerline.domain.OrderIds;
import com.specshield.ledgerline.domain.ledger.AccountCode;
import com.specshield.ledgerline.domain.ledger.EntryType;
import com.specshield.ledgerline.domain.ledger.FeeSchedule;
import com.specshield.ledgerline.domain.ledger.JournalEntry;
import com.specshield.ledgerline.domain.ledger.JournalLine;
import com.specshield.ledgerline.domain.recon.BankStatementLine;
import com.specshield.ledgerline.domain.recon.BreakLayer;
import com.specshield.ledgerline.domain.recon.BreakStatus;
import com.specshield.ledgerline.domain.recon.BreakTransitionException;
import com.specshield.ledgerline.domain.recon.BreakType;
import com.specshield.ledgerline.domain.recon.Direction;
import com.specshield.ledgerline.domain.recon.FourEyesViolationException;
import com.specshield.ledgerline.domain.recon.MatchCandidate;
import com.specshield.ledgerline.domain.recon.MatchResult;
import com.specshield.ledgerline.domain.recon.MatchRule;
import com.specshield.ledgerline.domain.recon.OwnerTeam;
import com.specshield.ledgerline.domain.recon.ReportingCategory;
import com.specshield.ledgerline.domain.recon.ResolutionCode;
import com.specshield.ledgerline.domain.recon.SettlementLine;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class BreakQueueServiceTest {

    static final Instant NOW = Instant.parse("2027-01-04T10:00:00Z");
    static final UUID RUN = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-0000000000f9");
    static final UUID ORDER = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-7f3a9c210001");
    static final String ACCT = "mp_acct_0a1b2c3d";
    static final String MAKER = "operator:maker";
    static final String CHECKER = "operator:checker";
    static final LocalDate DAY = ReconSamples.DAY;

    final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    final InMemory.Journal journal = new InMemory.Journal();
    final InMemory.Orders orders = new InMemory.Orders();
    final InMemory.Audit auditRows = new InMemory.Audit();
    final BreakStore breaks = mock(BreakStore.class);
    final ReconRunStore runs = mock(ReconRunStore.class);
    final SettlementStore settlements = mock(SettlementStore.class);
    final BankStatementStore statements = mock(BankStatementStore.class);
    final ReconRunService recon = mock(ReconRunService.class);
    final LedgerService ledger = new LedgerService(
            journal,
            new LedgerProperties("mp_acct_live", 290, 30),
            FeeSchedule.DEFAULT,
            new OrderIds(clock, new SplittableRandom(9)),
            clock);
    final BreakQueueService service = new BreakQueueService(
            breaks,
            runs,
            settlements,
            statements,
            orders,
            ledger,
            recon,
            new ReconAudit(auditRows, clock, JsonMapper.builder().build()),
            ReconSamples.properties(),
            clock);

    BreakQueueServiceTest() {
        when(runs.findRun(RUN))
                .thenReturn(Optional.of(new ReconRun(
                        RUN, "x", ACCT, DAY, RunStatus.COMPLETED, NOW, NOW, "recon:x", null, null, Map.of(), null)));
        when(breaks.assign(anyLong(), anyLong(), any(), any(), any(), anyString(), any(), any()))
                .thenReturn(true);
        when(breaks.propose(anyLong(), anyLong(), any(), any(), any(), any(), any(), anyString(), any(), any()))
                .thenReturn(true);
        when(breaks.approve(anyLong(), anyLong(), any(), anyString(), any(), any(), any()))
                .thenReturn(true);
        when(breaks.reject(anyLong(), anyLong(), anyString(), any(), any())).thenReturn(true);
    }

    static StoredBreak stored(
            long id,
            BreakType type,
            BreakStatus status,
            long version,
            Long lineId,
            Long bankLineId,
            Long expected,
            Long actual,
            Map<String, Long> effects,
            List<MatchCandidate> candidates) {
        return new StoredBreak(
                id,
                RUN,
                type.layer(),
                type,
                type.defaultSeverity(),
                status,
                type.owner(),
                ORDER,
                "mp_1",
                "po_7f3a9c21d0e4",
                null,
                lineId,
                bankLineId,
                expected,
                actual,
                effects,
                NOW,
                null,
                NOW,
                null,
                candidates,
                List.of(),
                null,
                null,
                version);
    }

    static StoredBreak simple(long id, BreakType type, BreakStatus status, long version) {
        return stored(id, type, status, version, 11L, 12L, 175L, 186L, Map.of("1100", -11L), List.of());
    }

    static SettlementLine line(ReportingCategory category, UUID orderId, long gross, long fee, String related) {
        return new SettlementLine(
                11L,
                1,
                "txn_1",
                null,
                null,
                category,
                "mp_1",
                orderId,
                gross,
                fee,
                gross - fee,
                NOW,
                DAY,
                "d",
                null,
                related);
    }

    void found(StoredBreak b) {
        when(breaks.findById(b.id())).thenReturn(Optional.of(b));
    }

    void proposed(long id, ResolutionCode code, String candidate) {
        when(breaks.findProposal(id))
                .thenReturn(Optional.of(new Proposal(code, "why", MAKER, NOW, candidate, null, null, null)));
    }

    JournalEntry only() {
        assertThat(journal.entries()).hasSize(1);
        return journal.entries().getFirst();
    }

    @Test
    @DisplayName("assign routes an OPEN break to a team, with its event and an audit row")
    void assign() {
        found(simple(1, BreakType.FEE_MISMATCH, BreakStatus.OPEN, 0));

        service.assign(1, 0, OwnerTeam.ACCOUNTING, "mine", MAKER);

        verify(breaks)
                .assign(1, 0, BreakStatus.OPEN, BreakStatus.INVESTIGATING, OwnerTeam.ACCOUNTING, MAKER, "mine", NOW);
        AuditRecord audit = auditRows.records.getFirst();
        assertThat(audit.kind()).isEqualTo("RECON_BREAK_ASSIGNED");
        assertThat(audit.actor()).isEqualTo(MAKER);
        assertThat(audit.detailJson())
                .isEqualTo("{\"breakId\":1,\"runId\":\"" + RUN
                        + "\",\"breakType\":\"FEE_MISMATCH\",\"from\":\"OPEN\",\"to\":\"INVESTIGATING\",\"code\":null,"
                        + "\"note\":\"mine\"}");
    }

    @Test
    @DisplayName("a stale version, an unknown break, or a row changed meanwhile is refused")
    void guards() {
        found(simple(1, BreakType.FEE_MISMATCH, BreakStatus.OPEN, 3));
        assertThatThrownBy(() -> service.assign(1, 2, OwnerTeam.ACCOUNTING, null, MAKER))
                .isInstanceOf(BreakTransitionException.class)
                .hasMessage("break 1 has changed: version 2 is stale, the current version is 3");
        assertThatThrownBy(() -> service.assign(2, 0, OwnerTeam.ACCOUNTING, null, MAKER))
                .isInstanceOf(ReconBreakNotFoundException.class);

        when(breaks.assign(anyLong(), anyLong(), any(), any(), any(), anyString(), any(), any()))
                .thenReturn(false);
        assertThatThrownBy(() -> service.assign(1, 3, OwnerTeam.ACCOUNTING, null, MAKER))
                .isInstanceOf(BreakTransitionException.class)
                .hasMessage("the break changed while this request was handled; reload it");
        assertThat(auditRows.records).isEmpty();
    }

    @Test
    @DisplayName("propose, approve and reject also refuse a row that changed meanwhile, and audit nothing")
    void changedMeanwhile() {
        found(simple(1, BreakType.FEE_MISMATCH, BreakStatus.OPEN, 0));
        found(simple(2, BreakType.FEE_MISMATCH, BreakStatus.PENDING_APPROVAL, 1));
        proposed(2, ResolutionCode.PSP_ERROR_CLAIMED, null);
        when(breaks.propose(anyLong(), anyLong(), any(), any(), any(), any(), any(), anyString(), any(), any()))
                .thenReturn(false);
        when(breaks.approve(anyLong(), anyLong(), any(), anyString(), any(), any(), any()))
                .thenReturn(false);
        when(breaks.reject(anyLong(), anyLong(), anyString(), any(), any())).thenReturn(false);

        assertThatThrownBy(() -> service.propose(1, 0, ResolutionCode.PSP_ERROR_CLAIMED, "x", null, MAKER))
                .hasMessage("the break changed while this request was handled; reload it");
        assertThatThrownBy(() -> service.approve(2, 1, null, CHECKER))
                .hasMessage("the break changed while this request was handled; reload it");
        assertThatThrownBy(() -> service.reject(2, 1, "no", CHECKER))
                .hasMessage("the break changed while this request was handled; reload it");
        assertThat(auditRows.records).isEmpty();
        verify(recon, never()).refreshL3(any());
    }

    @Test
    @DisplayName("a claim below the threshold resolves at once without a posting, and re-proves L3")
    void claim() {
        found(simple(1, BreakType.FEE_MISMATCH, BreakStatus.INVESTIGATING, 1));

        service.propose(1, 1, ResolutionCode.PSP_ERROR_CLAIMED, "claim", null, MAKER);

        verify(breaks)
                .propose(
                        1,
                        1,
                        BreakStatus.INVESTIGATING,
                        BreakStatus.RESOLVED,
                        ResolutionCode.PSP_ERROR_CLAIMED,
                        "claim",
                        null,
                        MAKER,
                        NOW,
                        null);
        assertThat(journal.entries()).isEmpty();
        verify(recon).refreshL3(RUN);
        assertThat(auditRows.records.getFirst().kind()).isEqualTo("RECON_BREAK_PROPOSED");
        assertThat(auditRows.records.getFirst().detailJson()).contains("\"code\":\"PSP_ERROR_CLAIMED\"");
    }

    @Test
    @DisplayName("an adjustment waits for approval: nothing is booked and L3 is not re-proved yet")
    void pending() {
        found(simple(1, BreakType.FEE_MISMATCH, BreakStatus.OPEN, 0));

        service.propose(1, 0, ResolutionCode.BOOKED_ADJUSTMENT, "book it", null, MAKER);

        verify(breaks)
                .propose(
                        1,
                        0,
                        BreakStatus.OPEN,
                        BreakStatus.PENDING_APPROVAL,
                        ResolutionCode.BOOKED_ADJUSTMENT,
                        "book it",
                        null,
                        MAKER,
                        NOW,
                        null);
        assertThat(journal.entries()).isEmpty();
        verify(recon, never()).refreshL3(any());
    }

    @Test
    @DisplayName("an approved fee adjustment books FEE_ADJUSTMENT as the approver and links it")
    void feeAdjustment() {
        found(simple(1, BreakType.FEE_MISMATCH, BreakStatus.PENDING_APPROVAL, 1));
        proposed(1, ResolutionCode.BOOKED_ADJUSTMENT, null);

        service.approve(1, 1, "ok", CHECKER);

        JournalEntry entry = only();
        assertThat(entry.type()).isEqualTo(EntryType.FEE_ADJUSTMENT);
        assertThat(entry.sourceType()).isEqualTo("RECON_BREAK");
        assertThat(entry.sourceId()).isEqualTo("1:BOOKED_ADJUSTMENT");
        assertThat(entry.processorAccountId()).isEqualTo(ACCT);
        assertThat(entry.effectiveAt()).isEqualTo(NOW);
        assertThat(entry.lines())
                .containsExactly(
                        JournalLine.debit(AccountCode.PROCESSOR_FEES, Money.usd(11)),
                        JournalLine.credit(AccountCode.PROCESSOR_RECEIVABLE, Money.usd(11)));
        assertThat(journal.rows.getFirst().createdBy()).isEqualTo(CHECKER);
        verify(breaks).approve(1, 1, BreakStatus.RESOLVED, CHECKER, "ok", NOW, entry.id());
        verify(recon).refreshL3(RUN);
        assertThat(auditRows.records.getFirst().kind()).isEqualTo("RECON_BREAK_APPROVED");
    }

    @Test
    @DisplayName("the proposer cannot approve their own proposal")
    void fourEyes() {
        found(simple(1, BreakType.FEE_MISMATCH, BreakStatus.PENDING_APPROVAL, 1));
        proposed(1, ResolutionCode.BOOKED_ADJUSTMENT, null);

        assertThatThrownBy(() -> service.approve(1, 1, null, MAKER)).isInstanceOf(FourEyesViolationException.class);
        assertThat(journal.entries()).isEmpty();
    }

    @Test
    @DisplayName("a missing capture is booked from the processor line, with its order only when Ledgerline has it")
    void missingInLedger() {
        found(simple(1, BreakType.MISSING_IN_LEDGER, BreakStatus.PENDING_APPROVAL, 1));
        proposed(1, ResolutionCode.BOOKED_ADJUSTMENT, null);
        when(settlements.findLine(11)).thenReturn(Optional.of(line(ReportingCategory.CHARGE, ORDER, 3300, 126, null)));

        service.approve(1, 1, null, CHECKER);

        JournalEntry capture = only();
        assertThat(capture.type()).isEqualTo(EntryType.CAPTURE);
        assertThat(capture.orderId()).isNull();
        assertThat(capture.paymentId()).isEqualTo("mp_1");
        assertThat(capture.lines())
                .containsExactly(
                        JournalLine.debit(AccountCode.PROCESSOR_RECEIVABLE, Money.usd(3174)),
                        JournalLine.debit(AccountCode.PROCESSOR_FEES, Money.usd(126)),
                        JournalLine.credit(AccountCode.SALES_REVENUE, Money.usd(3300)));
    }

    @Test
    @DisplayName("refunds and disputes are booked from the line, with the order Ledgerline knows")
    void refundAndDispute() {
        orders.insert(InMemory.order(ORDER, com.specshield.ledgerline.domain.OrderStatus.PAID, NOW));
        found(simple(1, BreakType.REFUND_NOT_BOOKED, BreakStatus.PENDING_APPROVAL, 1));
        proposed(1, ResolutionCode.BOOKED_ADJUSTMENT, null);
        when(settlements.findLine(11)).thenReturn(Optional.of(line(ReportingCategory.REFUND, ORDER, -2000, 0, null)));

        service.approve(1, 1, null, CHECKER);

        JournalEntry refund = only();
        assertThat(refund.type()).isEqualTo(EntryType.REFUND);
        assertThat(refund.orderId()).isEqualTo(ORDER);
        assertThat(refund.total().amountMinor()).isEqualTo(2000);

        found(simple(2, BreakType.DISPUTE_NOT_BOOKED, BreakStatus.PENDING_APPROVAL, 1));
        proposed(2, ResolutionCode.BOOKED_ADJUSTMENT, null);
        when(settlements.findLine(11))
                .thenReturn(Optional.of(line(ReportingCategory.DISPUTE, ORDER, -4999, 1500, null)));
        service.approve(2, 1, null, CHECKER);
        JournalEntry dispute = journal.entries().getLast();
        assertThat(dispute.type()).isEqualTo(EntryType.DISPUTE);
        assertThat(dispute.sourceId()).isEqualTo("2:BOOKED_ADJUSTMENT");
        assertThat(dispute.lines())
                .containsExactly(
                        JournalLine.debit(AccountCode.REFUNDS_AND_CHARGEBACKS, Money.usd(4999)),
                        JournalLine.debit(AccountCode.DISPUTE_FEES, Money.usd(1500)),
                        JournalLine.credit(AccountCode.PROCESSOR_RECEIVABLE, Money.usd(6499)));
    }

    @Test
    @DisplayName("a missed payout reversal and a bank fee are booked from their lines")
    void reversalAndBankFee() {
        found(simple(1, BreakType.PAYOUT_REVERSAL_NOT_BOOKED, BreakStatus.PENDING_APPROVAL, 1));
        proposed(1, ResolutionCode.BOOKED_ADJUSTMENT, null);
        when(settlements.findLine(11))
                .thenReturn(Optional.of(line(ReportingCategory.PAYOUT_REVERSAL, null, 4824, 0, "po_failed")));

        service.approve(1, 1, null, CHECKER);

        JournalEntry reversal = only();
        assertThat(reversal.type()).isEqualTo(EntryType.PAYOUT_REVERSAL);
        assertThat(reversal.payoutId()).isEqualTo("po_failed");
        assertThat(reversal.total().amountMinor()).isEqualTo(4824);

        found(simple(2, BreakType.UNEXPECTED_BANK_DEBIT, BreakStatus.PENDING_APPROVAL, 1));
        proposed(2, ResolutionCode.BOOKED_ADJUSTMENT, null);
        when(statements.findLine(12))
                .thenReturn(Optional.of(new BankStatementLine(
                        12L, 1, "698", Direction.DEBIT, 3500, DAY, "B1", null, "FEE", List.of())));
        service.approve(2, 1, null, CHECKER);
        JournalEntry fee = journal.entries().getLast();
        assertThat(fee.type()).isEqualTo(EntryType.BANK_FEE);
        assertThat(fee.total().amountMinor()).isEqualTo(3500);
    }

    @Test
    @DisplayName("an approved write-off posts against the break's single account and ends WRITTEN_OFF")
    void writeOff() {
        found(simple(1, BreakType.AMOUNT_MISMATCH, BreakStatus.PENDING_APPROVAL, 1));
        proposed(1, ResolutionCode.WRITE_OFF, null);

        service.approve(1, 1, null, CHECKER);

        JournalEntry entry = only();
        assertThat(entry.type()).isEqualTo(EntryType.WRITE_OFF);
        assertThat(entry.sourceId()).isEqualTo("1:WRITE_OFF");
        assertThat(entry.lines())
                .containsExactly(
                        JournalLine.debit(AccountCode.RECON_WRITE_OFFS, Money.usd(11)),
                        JournalLine.credit(AccountCode.PROCESSOR_RECEIVABLE, Money.usd(11)));
        verify(breaks).approve(1, 1, BreakStatus.WRITTEN_OFF, CHECKER, null, NOW, entry.id());
    }

    @Test
    @DisplayName("an adjustment without its source record, or of a type without one, is refused")
    void adjustmentRefused() {
        found(stored(
                1,
                BreakType.MISSING_IN_LEDGER,
                BreakStatus.PENDING_APPROVAL,
                1,
                null,
                null,
                null,
                1L,
                Map.of(),
                List.of()));
        proposed(1, ResolutionCode.BOOKED_ADJUSTMENT, null);
        assertThatThrownBy(() -> service.approve(1, 1, null, CHECKER))
                .isInstanceOf(BreakTransitionException.class)
                .hasMessage("break 1 has no settlement line to book from");

        found(stored(
                2,
                BreakType.UNEXPECTED_BANK_DEBIT,
                BreakStatus.PENDING_APPROVAL,
                1,
                null,
                null,
                null,
                1L,
                Map.of(),
                List.of()));
        proposed(2, ResolutionCode.BOOKED_ADJUSTMENT, null);
        assertThatThrownBy(() -> service.approve(2, 1, null, CHECKER))
                .hasMessage("break 2 has no bank line to book from");

        found(simple(3, BreakType.AMOUNT_MISMATCH, BreakStatus.PENDING_APPROVAL, 1));
        proposed(3, ResolutionCode.BOOKED_ADJUSTMENT, null);
        assertThatThrownBy(() -> service.approve(3, 1, null, CHECKER))
                .hasMessage("no adjustment is defined for AMOUNT_MISMATCH");
        assertThat(journal.entries()).isEmpty();
        verify(breaks, never()).approve(anyLong(), anyLong(), any(), anyString(), any(), any(), any());
    }

    @Test
    @DisplayName("rejecting clears the proposal, keeps its code in the audit, and needs a note")
    void reject() {
        found(simple(1, BreakType.FEE_MISMATCH, BreakStatus.PENDING_APPROVAL, 1));
        proposed(1, ResolutionCode.BOOKED_ADJUSTMENT, null);

        service.reject(1, 1, "not yet", CHECKER);

        verify(breaks).reject(1, 1, CHECKER, "not yet", NOW);
        assertThat(auditRows.records.getFirst().kind()).isEqualTo("RECON_BREAK_REJECTED");
        assertThat(auditRows.records.getFirst().detailJson())
                .contains("\"from\":\"PENDING_APPROVAL\",\"to\":\"INVESTIGATING\",\"code\":\"BOOKED_ADJUSTMENT\"");
        assertThatThrownBy(() -> service.reject(1, 1, " ", CHECKER)).isInstanceOf(BreakTransitionException.class);
    }

    @Test
    @DisplayName("a manual match deposits the payout, records a MANUAL match and narrows the open siblings")
    void matchManually() {
        MatchCandidate c101 = new MatchCandidate("101", 4824, DAY, 80, List.of());
        MatchCandidate c102 = new MatchCandidate("102", 4824, DAY, 70, List.of());
        MatchCandidate c103 = new MatchCandidate("103", 4824, DAY, 60, List.of());
        StoredBreak b = stored(
                1,
                BreakType.AMBIGUOUS_MATCH,
                BreakStatus.OPEN,
                0,
                null,
                null,
                4824L,
                null,
                Map.of("1000", 4824L),
                List.of(c101, c102));
        found(b);
        StoredBreak twoLeft = stored(
                2,
                BreakType.AMBIGUOUS_MATCH,
                BreakStatus.OPEN,
                0,
                null,
                null,
                4824L,
                null,
                Map.of(),
                List.of(c101, c102));
        StoredBreak threeLeft = stored(
                3,
                BreakType.AMBIGUOUS_MATCH,
                BreakStatus.INVESTIGATING,
                0,
                null,
                null,
                4824L,
                null,
                Map.of(),
                List.of(c101, c102, c103));
        StoredBreak closed = stored(
                4,
                BreakType.AMBIGUOUS_MATCH,
                BreakStatus.RESOLVED,
                1,
                null,
                null,
                4824L,
                null,
                Map.of(),
                List.of(c101, c102));
        StoredBreak other = stored(
                5, BreakType.AMBIGUOUS_MATCH, BreakStatus.OPEN, 0, null, null, 4824L, null, Map.of(), List.of(c103));
        when(breaks.findByRun(RUN, new BreakFilter(null, BreakType.AMBIGUOUS_MATCH, null)))
                .thenReturn(List.of(b, twoLeft, threeLeft, closed, other));
        when(statements.findLine(101))
                .thenReturn(Optional.of(new BankStatementLine(
                        101L, 1, "165", Direction.CREDIT, 4824, DAY, "B1", null, "MOCKPAY TRANSFER", List.of())));

        service.propose(1, 0, ResolutionCode.MATCHED_MANUALLY, "same day", "101", MAKER);

        JournalEntry deposit = only();
        assertThat(deposit.type()).isEqualTo(EntryType.BANK_DEPOSIT);
        assertThat(deposit.sourceType()).isEqualTo("BANK_LINE");
        assertThat(deposit.sourceId()).isEqualTo("101");
        assertThat(deposit.payoutId()).isEqualTo("po_7f3a9c21d0e4");
        assertThat(deposit.effectiveAt()).isEqualTo(Instant.parse("2026-12-24T00:00:00Z"));
        assertThat(journal.rows.getFirst().createdBy()).isEqualTo(MAKER);
        ArgumentCaptor<List<MatchResult>> match = ArgumentCaptor.captor();
        verify(runs).insertMatches(eq(RUN), match.capture(), eq(MAKER), eq(NOW));
        assertThat(match.getValue()).singleElement().satisfies(m -> {
            assertThat(m.layer()).isEqualTo(BreakLayer.L2);
            assertThat(m.rule()).isEqualTo(MatchRule.MANUAL);
            assertThat(m.bankLineId()).isEqualTo(101L);
            assertThat(m.score()).isEqualTo(80);
            assertThat(m.amountMinor()).isEqualTo(4824);
        });
        verify(breaks).replaceCandidates(2, List.of(c102), "MATCH_REMAINING_CANDIDATE");
        verify(breaks).replaceCandidates(eq(3L), eq(List.of(c102, c103)), isNull());
        verify(breaks, never()).replaceCandidates(eq(4L), anyList(), any());
        verify(breaks, never()).replaceCandidates(eq(5L), anyList(), any());
        verify(breaks, never()).replaceCandidates(eq(1L), anyList(), any());
        verify(breaks)
                .propose(
                        1,
                        0,
                        BreakStatus.OPEN,
                        BreakStatus.RESOLVED,
                        ResolutionCode.MATCHED_MANUALLY,
                        "same day",
                        "101",
                        MAKER,
                        NOW,
                        deposit.id());
        verify(recon).refreshL3(RUN);
    }

    @Test
    @DisplayName("a manual match must name one of the break's candidates, whose bank line exists")
    void matchRefused() {
        StoredBreak b = stored(
                1,
                BreakType.AMBIGUOUS_MATCH,
                BreakStatus.OPEN,
                0,
                null,
                null,
                4824L,
                null,
                Map.of(),
                List.of(new MatchCandidate("101", 4824, DAY, 80, List.of())));
        found(b);

        assertThatThrownBy(() -> service.propose(1, 0, ResolutionCode.MATCHED_MANUALLY, "x", "102", MAKER))
                .isInstanceOf(BreakTransitionException.class)
                .hasMessage("candidate 102 is not one of break 1's candidates");
        assertThatThrownBy(() -> service.propose(1, 0, ResolutionCode.MATCHED_MANUALLY, "x", "101", MAKER))
                .isInstanceOf(BreakTransitionException.class)
                .hasMessage("bank line 101 not found");
        assertThat(journal.entries()).isEmpty();
    }
}
