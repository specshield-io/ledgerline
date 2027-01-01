package com.specshield.ledgerline.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.specshield.ledgerline.ReconSamples;
import com.specshield.ledgerline.application.BankStatementStore.StoredBankStatement;
import com.specshield.ledgerline.application.BreakStore.BreakFilter;
import com.specshield.ledgerline.application.BreakStore.NewBreak;
import com.specshield.ledgerline.application.BreakStore.StoredBreak;
import com.specshield.ledgerline.application.ReconRunStore.ReconRun;
import com.specshield.ledgerline.application.ReconRunStore.RunStatus;
import com.specshield.ledgerline.application.SettlementStore.StoredSettlementFile;
import com.specshield.ledgerline.domain.Money;
import com.specshield.ledgerline.domain.OrderIds;
import com.specshield.ledgerline.domain.ledger.AccountCode;
import com.specshield.ledgerline.domain.ledger.EntrySource;
import com.specshield.ledgerline.domain.ledger.EntryType;
import com.specshield.ledgerline.domain.ledger.FeeSchedule;
import com.specshield.ledgerline.domain.ledger.InvariantCode;
import com.specshield.ledgerline.domain.ledger.InvariantResult;
import com.specshield.ledgerline.domain.ledger.InvariantStatus;
import com.specshield.ledgerline.domain.ledger.JournalEntry;
import com.specshield.ledgerline.domain.ledger.JournalLine;
import com.specshield.ledgerline.domain.ledger.PostingRules;
import com.specshield.ledgerline.domain.recon.BankStatementLine;
import com.specshield.ledgerline.domain.recon.BreakLayer;
import com.specshield.ledgerline.domain.recon.BreakStatus;
import com.specshield.ledgerline.domain.recon.BreakType;
import com.specshield.ledgerline.domain.recon.Direction;
import com.specshield.ledgerline.domain.recon.MatchResult;
import com.specshield.ledgerline.domain.recon.MatchRule;
import com.specshield.ledgerline.domain.recon.PayoutStatus;
import com.specshield.ledgerline.domain.recon.ReportingCategory;
import com.specshield.ledgerline.domain.recon.ResolutionCode;
import com.specshield.ledgerline.domain.recon.SettlementLine;
import com.specshield.ledgerline.domain.recon.SettlementPayout;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.UUID;
import net.javacrumbs.shedlock.core.DefaultLockingTaskExecutor;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.SimpleLock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import tools.jackson.databind.json.JsonMapper;

class ReconRunServiceTest {

    static final String ACCT = ReconSamples.ACCOUNT;
    static final LocalDate DAY = ReconSamples.DAY;
    static final String PAYOUT = ReconSamples.PAYOUT_ID;
    static final String TOKEN = "PO-7F3A9C21";
    static final Instant NOW = Instant.parse("2026-12-24T07:00:00Z");
    static final UUID RUN = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-0000000000c1");
    static final UUID FILE = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-0000000000f1");
    static final UUID STATEMENT = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-0000000000b1");
    static final UUID LATER = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-0000000000b2");

    /** A lock provider that is either free (records what was asked) or taken. */
    static final class Locks implements LockProvider {
        boolean taken;
        final List<LockConfiguration> asked = new ArrayList<>();

        @Override
        public Optional<SimpleLock> lock(LockConfiguration configuration) {
            asked.add(configuration);
            return taken ? Optional.empty() : Optional.of(() -> {});
        }
    }

    Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    final InMemory.Journal journal = new InMemory.Journal();
    final InMemory.Audit auditRows = new InMemory.Audit();
    final ReconRunStore runs = mock(ReconRunStore.class);
    final BreakStore breaks = mock(BreakStore.class);
    final SettlementStore settlements = mock(SettlementStore.class);
    final BankStatementStore statements = mock(BankStatementStore.class);
    final LedgerInvariantService invariants = mock(LedgerInvariantService.class);
    final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    final Locks lockProvider = new Locks();
    LedgerService ledger;
    ReconRunService service;

    @BeforeEach
    void wire() {
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        build();
    }

    void build() {
        ledger = new LedgerService(
                journal,
                new LedgerProperties("mp_acct_live", 290, 30),
                FeeSchedule.DEFAULT,
                new OrderIds(clock, new SplittableRandom(3)),
                clock);
        service = new ReconRunService(
                runs,
                breaks,
                settlements,
                statements,
                journal,
                ledger,
                invariants,
                new DefaultLockingTaskExecutor(lockProvider),
                transactions,
                new ReconAudit(auditRows, clock, JsonMapper.builder().build()),
                ReconSamples.calendar(),
                ReconSamples.properties(),
                new OrderIds(clock, new SplittableRandom(5)),
                clock);
    }

    static ReconRun run(RunStatus status, UUID fileId) {
        return new ReconRun(RUN, null, ACCT, DAY, status, NOW, null, "recon", fileId, null, Map.of(), null);
    }

    static SettlementLine line(
            long id, String txn, ReportingCategory category, String paymentId, long gross, long fee) {
        return new SettlementLine(
                id,
                (int) id,
                txn,
                PAYOUT,
                ReconSamples.PAYOUT_AT,
                category,
                paymentId,
                null,
                gross,
                fee,
                gross - fee,
                Instant.parse("2026-12-23T14:05:00Z"),
                DAY,
                "Ledgerline demo order",
                null,
                null);
    }

    static SettlementPayout payout(String payoutId, long amount) {
        return new SettlementPayout(
                payoutId,
                ReconSamples.PAYOUT_AT,
                DAY,
                amount,
                PayoutStatus.PAID,
                ReconSamples.TRACE_ID,
                "PO-" + payoutId.substring(3, 11).toUpperCase(java.util.Locale.ROOT),
                "MOCKPAY");
    }

    static BankStatementLine bankLine(
            long id,
            String type,
            Direction direction,
            long amount,
            LocalDate valueDate,
            String customerRef,
            String text) {
        return new BankStatementLine(
                id, (int) id % 100, type, direction, amount, valueDate, "B" + id, customerRef, text, List.of());
    }

    static InvariantResult result(InvariantCode code, InvariantStatus status, Long expected, Long actual) {
        return new InvariantResult(code, status, expected, actual, "detail", List.of());
    }

    static StoredBreak stored(
            long id, BreakType type, BreakStatus status, String payoutId, LocalDate expectedBy, String action) {
        return new StoredBreak(
                id,
                RUN,
                type.layer(),
                type,
                type.defaultSeverity(),
                status,
                type.owner(),
                null,
                null,
                payoutId,
                null,
                null,
                null,
                100L,
                null,
                Map.of(),
                NOW,
                expectedBy,
                NOW,
                action,
                List.of(),
                List.of(),
                null,
                null,
                0);
    }

    /** One charge settled by one payout of 48.24, deposited with its reference, plus a bank fee. */
    void day() {
        when(runs.findRun(RUN)).thenReturn(Optional.of(run(RunStatus.RUNNING, null)));
        when(settlements.findFile(FILE))
                .thenReturn(Optional.of(new StoredSettlementFile(FILE, ACCT, DAY, Instant.ofEpochMilli(1_000), 0)));
        when(settlements.linesForFile(FILE))
                .thenReturn(List.of(
                        line(1, "txn_1", ReportingCategory.CHARGE, "mp_1", 4999, 175),
                        line(2, "txn_po", ReportingCategory.PAYOUT, null, -4824, 0)));
        when(settlements.payoutsForAccount(ACCT))
                .thenReturn(List.of(payout(PAYOUT, 4824), payout("po_0a1b2c3d4e5f", 999)));
        when(statements.findStatement(STATEMENT))
                .thenReturn(Optional.of(new StoredBankStatement(
                        STATEMENT, ACCT, "000123456789", DAY, Instant.ofEpochMilli(2_000), 0, null)));
        when(statements.lines(STATEMENT))
                .thenReturn(List.of(
                        bankLine(101, "165", Direction.CREDIT, 4824, DAY, TOKEN, "MOCKPAY TRANSFER " + TOKEN),
                        bankLine(102, "698", Direction.DEBIT, 3500, DAY, null, "MONTHLY SERVICE FEE")));
        ledger.post(
                PostingRules.capture(
                        new EntrySource(
                                ledger.newEntryId(),
                                "PAYMENT_EVENT",
                                "evt_1",
                                ACCT,
                                Instant.parse("2026-12-23T14:05:00Z")),
                        null,
                        "mp_1",
                        Money.usd(4999),
                        Money.usd(175)),
                "test");
        when(invariants.evaluate(ACCT))
                .thenReturn(List.of(
                        result(InvariantCode.PROCESSOR_RECEIVABLE_TIES, InvariantStatus.PASS, 0L, 0L),
                        result(InvariantCode.CASH_TIES_TO_BANK, InvariantStatus.FAIL, 100L, 90L)));
    }

    @SuppressWarnings("unchecked")
    private List<NewBreak> insertedBreaks(int call) {
        ArgumentCaptor<List<NewBreak>> captor = ArgumentCaptor.forClass(List.class);
        verify(breaks, times(2)).insertBreaks(eq(RUN), captor.capture(), eq("recon"), eq(NOW));
        return captor.getAllValues().get(call);
    }

    @Test
    @DisplayName("createRun stores a RUNNING run and audits RECON_RUN_STARTED as the trigger")
    void createRun() {
        UUID id = service.createRun(ACCT, DAY, "fee-drift", "recon:fee-drift");

        ArgumentCaptor<ReconRun> run = ArgumentCaptor.captor();
        verify(runs).createRun(run.capture());
        assertThat(run.getValue().id()).isEqualTo(id);
        assertThat(run.getValue().status()).isEqualTo(RunStatus.RUNNING);
        assertThat(run.getValue().startedAt()).isEqualTo(NOW);
        assertThat(run.getValue().scenario()).isEqualTo("fee-drift");
        assertThat(run.getValue().triggeredBy()).isEqualTo("recon:fee-drift");
        assertThat(run.getValue().businessDate()).isEqualTo(DAY);
        AuditRecord audit = auditRows.records.getFirst();
        assertThat(audit.kind()).isEqualTo("RECON_RUN_STARTED");
        assertThat(audit.actor()).isEqualTo("recon:fee-drift");
        assertThat(audit.detailJson())
                .isEqualTo("{\"runId\":\"" + id + "\",\"processorAccountId\":\"" + ACCT
                        + "\",\"businessDate\":\"2026-12-24\",\"scenario\":\"fee-drift\"}");

        service.createRun(ACCT, DAY, null, "operator:alex");
        service.createRun(ACCT, DAY, null, "recon");
        assertThat(auditRows.records.get(1).detailJson()).doesNotContain("scenario");
        assertThatThrownBy(() -> service.createRun(ACCT, DAY, null, "someone"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.createRun(ACCT, DAY, null, "reconx"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("execute matches, books the deposit, stores breaks with SLAs, adds L3 breaks and completes")
    void execute() {
        day();

        service.execute(RUN, FILE, STATEMENT);

        ArgumentCaptor<List<MatchResult>> matches = ArgumentCaptor.captor();
        verify(runs).insertMatches(eq(RUN), matches.capture(), eq("recon"), eq(NOW));
        assertThat(matches.getValue())
                .extracting(MatchResult::rule)
                .containsExactly(MatchRule.R1, MatchRule.R2, MatchRule.R3);

        JournalEntry deposit = journal.findBySource("BANK_LINE", "101").orElseThrow();
        assertThat(deposit.type()).isEqualTo(EntryType.BANK_DEPOSIT);
        assertThat(deposit.payoutId()).isEqualTo(PAYOUT);
        assertThat(deposit.processorAccountId()).isEqualTo(ACCT);
        assertThat(deposit.effectiveAt()).isEqualTo(Instant.parse("2026-12-24T00:00:00Z"));
        assertThat(deposit.lines())
                .containsExactly(
                        JournalLine.debit(AccountCode.CASH_BANK, Money.usd(4824)),
                        JournalLine.credit(AccountCode.CASH_IN_TRANSIT, Money.usd(4824)));
        assertThat(journal.rows.getLast().createdBy()).isEqualTo("recon");

        List<NewBreak> l2 = insertedBreaks(0);
        assertThat(l2).singleElement().satisfies(b -> {
            assertThat(b.draft().type()).isEqualTo(BreakType.UNEXPECTED_BANK_DEBIT);
            assertThat(b.slaDueAt()).isEqualTo(Instant.parse("2026-12-28T23:59:59Z"));
        });
        List<NewBreak> l3 = insertedBreaks(1);
        assertThat(l3).singleElement().satisfies(b -> {
            assertThat(b.draft().type()).isEqualTo(BreakType.CASH_VARIANCE);
            assertThat(b.draft().expectedMinor()).isEqualTo(100);
            assertThat(b.draft().actualMinor()).isEqualTo(90);
        });

        ArgumentCaptor<Map<String, Long>> stats = ArgumentCaptor.captor();
        verify(runs).complete(eq(RUN), stats.capture(), eq(FILE), eq(STATEMENT), eq(NOW));
        assertThat(stats.getValue())
                .containsEntry("ledgerItems", 1L)
                .containsEntry("settlementLines", 2L)
                .containsEntry("bankLines", 2L)
                .containsEntry("eligibleCount", 2L)
                .containsEntry("invariantsFailed", 1L)
                .containsEntry("settlementReceivedAtEpochMs", 1_000L)
                .containsEntry("bankReceivedAtEpochMs", 2_000L);
        verify(runs, never()).fail(any(), anyString(), any());

        InOrder order = inOrder(runs, breaks, invariants);
        order.verify(runs).insertMatches(any(), anyList(), anyString(), any());
        order.verify(breaks).insertBreaks(any(), anyList(), anyString(), any());
        order.verify(invariants).evaluate(ACCT);
        order.verify(breaks).insertBreaks(any(), anyList(), anyString(), any());
        order.verify(runs).complete(any(), any(), any(), any(), any());

        assertThat(auditRows.records).singleElement().satisfies(a -> {
            assertThat(a.kind()).isEqualTo("RECON_RUN_COMPLETED");
            assertThat(a.actor()).isEqualTo("recon");
            assertThat(a.detailJson())
                    .isEqualTo("{\"runId\":\"" + RUN + "\",\"processorAccountId\":\"" + ACCT
                            + "\",\"bankRerun\":false,\"openBreaks\":0,\"autoMatchRateCountBps\":0}");
        });
        LockConfiguration lock = lockProvider.asked.getFirst();
        assertThat(lock.getName()).isEqualTo("recon-run-" + ACCT);
        assertThat(lock.getLockAtMostFor()).isEqualTo(Duration.ofMinutes(2));
        assertThat(lock.getLockAtLeastFor()).isZero();
        verify(transactions).commit(any());
    }

    @Test
    @DisplayName("execute without files has no lines and skips the bank passes")
    void executeWithoutFiles() {
        when(runs.findRun(RUN)).thenReturn(Optional.of(run(RunStatus.RUNNING, null)));
        when(invariants.evaluate(ACCT)).thenReturn(List.of());

        service.execute(RUN, null, null);

        verify(settlements, never()).linesForFile(any());
        verify(statements, never()).lines(any());
        verify(runs).complete(eq(RUN), any(), eq(null), eq(null), eq(NOW));
    }

    @Test
    @DisplayName("a failing run rolls back, is marked FAILED with at most 500 characters, and rethrows")
    void failure() {
        day();
        when(statements.findStatement(STATEMENT)).thenThrow(new IllegalStateException("x".repeat(600)));

        assertThatThrownBy(() -> service.execute(RUN, FILE, STATEMENT)).isInstanceOf(IllegalStateException.class);

        verify(runs).fail(RUN, "x".repeat(500), NOW);
        verify(runs, never()).complete(any(), any(), any(), any(), any());
        verify(transactions).rollback(any());
        AuditRecord audit = auditRows.records.getFirst();
        assertThat(audit.kind()).isEqualTo("RECON_RUN_FAILED");
        assertThat(audit.actor()).isEqualTo("recon");
        assertThat(audit.detailJson()).contains("\"failureDetail\":\"xxx");
    }

    @Test
    @DisplayName("a failure without a message is recorded by its exception type; a short one as is")
    void failureDetails() {
        day();
        when(statements.findStatement(STATEMENT)).thenThrow(new IllegalStateException());
        assertThatThrownBy(() -> service.execute(RUN, FILE, STATEMENT)).isInstanceOf(IllegalStateException.class);
        verify(runs).fail(RUN, "IllegalStateException", NOW);

        doThrow(new IllegalStateException("y".repeat(500))).when(statements).findStatement(STATEMENT);
        assertThatThrownBy(() -> service.execute(RUN, FILE, STATEMENT)).isInstanceOf(IllegalStateException.class);
        verify(runs).fail(RUN, "y".repeat(500), NOW);
    }

    @Test
    @DisplayName("files of another account, or missing ones, fail the run")
    void wrongFiles() {
        day();
        when(settlements.findFile(FILE))
                .thenReturn(Optional.of(new StoredSettlementFile(FILE, "mp_acct_other", DAY, NOW, 0)));
        assertThatThrownBy(() -> service.execute(RUN, FILE, null))
                .hasMessage("settlement file " + FILE + " belongs to mp_acct_other");

        when(settlements.findFile(FILE)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.execute(RUN, FILE, null)).hasMessage("settlement file " + FILE + " not found");

        when(statements.findStatement(STATEMENT))
                .thenReturn(Optional.of(new StoredBankStatement(STATEMENT, "mp_acct_other", "1", DAY, NOW, 0, null)));
        assertThatThrownBy(() -> service.execute(RUN, null, STATEMENT))
                .hasMessage("bank statement " + STATEMENT + " belongs to mp_acct_other");
        when(statements.findStatement(STATEMENT)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.execute(RUN, null, STATEMENT))
                .hasMessage("bank statement " + STATEMENT + " not found");
        verify(runs, times(4)).fail(eq(RUN), anyString(), eq(NOW));
    }

    @Test
    @DisplayName("a run that finds the account's lock taken is rejected, marked FAILED and posts nothing")
    void lockTaken() {
        day();
        lockProvider.taken = true;
        int entries = journal.entries().size();

        assertThatThrownBy(() -> service.execute(RUN, FILE, STATEMENT))
                .isInstanceOf(ReconRunInProgressException.class)
                .hasMessage("another reconciliation run for " + ACCT + " is in progress")
                .satisfies(e -> assertThat(((ReconRunInProgressException) e).processorAccountId())
                        .isEqualTo(ACCT));

        verify(runs).fail(RUN, "another reconciliation run for " + ACCT + " is in progress", NOW);
        verify(runs, never()).insertMatches(any(), anyList(), anyString(), any());
        assertThat(journal.entries()).hasSize(entries);
    }

    @Test
    @DisplayName("only RUNNING runs execute and only COMPLETED runs re-run their bank layer")
    void runStates() {
        assertThatThrownBy(() -> service.execute(RUN, null, null)).isInstanceOf(ReconRunNotFoundException.class);
        assertThatThrownBy(() -> service.rerunBankLayer(RUN, LATER)).isInstanceOf(ReconRunNotFoundException.class);

        when(runs.findRun(RUN)).thenReturn(Optional.of(run(RunStatus.COMPLETED, null)));
        assertThatThrownBy(() -> service.execute(RUN, null, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("is COMPLETED, not RUNNING");

        when(runs.findRun(RUN)).thenReturn(Optional.of(run(RunStatus.FAILED, null)));
        assertThatThrownBy(() -> service.rerunBankLayer(RUN, LATER))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("is FAILED, not COMPLETED");
        verify(runs, never()).fail(any(), anyString(), any());
    }

    @Test
    @DisplayName("a bank re-run clears the arrived payout, escalates an overdue one and settles L3")
    void rerun() {
        clock = Clock.fixed(Instant.parse("2026-12-28T07:00:00Z"), ZoneOffset.UTC);
        build();
        Instant now = clock.instant();
        LocalDate monday = LocalDate.parse("2026-12-28");
        String other = "po_0a1b2c3d4e5f";
        when(runs.findRun(RUN)).thenReturn(Optional.of(run(RunStatus.COMPLETED, FILE)));
        when(settlements.findFile(FILE))
                .thenReturn(Optional.of(new StoredSettlementFile(FILE, ACCT, DAY, Instant.ofEpochMilli(1_000), 0)));
        when(settlements.linesForFile(FILE))
                .thenReturn(List.of(
                        line(1, "txn_1", ReportingCategory.CHARGE, "mp_1", 4999, 175),
                        line(2, "txn_po", ReportingCategory.PAYOUT, null, -4824, 0)));
        when(settlements.payoutsForAccount(ACCT)).thenReturn(List.of(payout(PAYOUT, 4824)));
        when(statements.findStatement(LATER))
                .thenReturn(Optional.of(new StoredBankStatement(
                        LATER, ACCT, "000123456789", monday, Instant.ofEpochMilli(3_000), 0, null)));
        when(statements.lines(LATER))
                .thenReturn(List.of(
                        bankLine(201, "165", Direction.CREDIT, 4824, monday, TOKEN, "MOCKPAY TRANSFER " + TOKEN)));
        when(runs.findMatches(RUN))
                .thenReturn(List.of(new MatchResult(
                        BreakLayer.L2, MatchRule.R3, null, null, PAYOUT, null, 4824, 100, Map.of("lines", 1))));
        StoredBreak arrived = stored(7, BreakType.PAYOUT_IN_TRANSIT, BreakStatus.IN_TRANSIT, PAYOUT, monday, null);
        StoredBreak late = stored(
                8, BreakType.PAYOUT_IN_TRANSIT, BreakStatus.IN_TRANSIT, other, LocalDate.parse("2026-12-24"), null);
        StoredBreak notYet = stored(
                12, BreakType.PAYOUT_IN_TRANSIT, BreakStatus.IN_TRANSIT, "po_9", LocalDate.parse("2026-12-28"), null);
        StoredBreak overdue = stored(14, BreakType.PAYOUT_OVERDUE, BreakStatus.OPEN, PAYOUT, null, null);
        StoredBreak mismatch = stored(15, BreakType.PAYOUT_AMOUNT_MISMATCH, BreakStatus.OPEN, PAYOUT, null, null);
        when(breaks.findOpenL2ByPayout(PAYOUT)).thenReturn(List.of(arrived, overdue, mismatch));
        when(breaks.findByRun(RUN, new BreakFilter(BreakStatus.IN_TRANSIT, BreakType.PAYOUT_IN_TRANSIT, null)))
                .thenReturn(List.of(arrived, late, notYet));
        when(breaks.findByRun(RUN, new BreakFilter(null, null, BreakLayer.L3)))
                .thenReturn(List.of(
                        stored(9, BreakType.CASH_VARIANCE, BreakStatus.OPEN, null, null, "EXPLAIN_CASH_VARIANCE"),
                        stored(
                                10,
                                BreakType.CLEARING_NOT_EXPLAINED,
                                BreakStatus.OPEN,
                                null,
                                null,
                                "EXPLAIN_PROCESSOR_RECEIVABLE"),
                        stored(
                                11,
                                BreakType.CASH_VARIANCE,
                                BreakStatus.AUTO_CLEARED,
                                null,
                                null,
                                "EXPLAIN_CASH_VARIANCE"),
                        stored(13, BreakType.CLEARING_NOT_EXPLAINED, BreakStatus.OPEN, null, null, null)));
        when(invariants.evaluate(ACCT))
                .thenReturn(List.of(
                        result(InvariantCode.PROCESSOR_RECEIVABLE_TIES, InvariantStatus.FAIL, 0L, 5L),
                        result(InvariantCode.CASH_TIES_TO_BANK, InvariantStatus.PASS, 4824L, 4824L),
                        result(InvariantCode.SUSPENSE_NOT_AGED, InvariantStatus.FAIL, 0L, 1L)));

        service.rerunBankLayer(RUN, LATER);

        assertThat(journal.findBySource("BANK_LINE", "201")).isPresent();
        verify(breaks).autoClear(eq(7L), eq(ResolutionCode.MATCHED_LATE), eq("recon"), anyString(), eq(now));
        verify(breaks).autoClear(eq(14L), eq(ResolutionCode.MATCHED_LATE), eq("recon"), anyString(), eq(now));
        verify(breaks, never()).autoClear(eq(15L), any(), anyString(), anyString(), any());
        ArgumentCaptor<List<MatchResult>> rerunMatches = ArgumentCaptor.captor();
        verify(runs).insertMatches(eq(RUN), rerunMatches.capture(), eq("recon"), eq(now));
        assertThat(rerunMatches.getValue()).extracting(MatchResult::rule).containsExactly(MatchRule.R2);
        verify(breaks)
                .escalateToOverdue(
                        eq(8L), eq(Instant.parse("2026-12-29T23:59:59Z")), eq("recon"), anyString(), eq(now));
        verify(breaks, never()).escalateToOverdue(eq(12L), any(), anyString(), anyString(), any());
        verify(breaks, never()).escalateToOverdue(eq(7L), any(), anyString(), anyString(), any());
        verify(breaks).autoClear(eq(9L), eq(null), eq("recon"), anyString(), eq(now));
        verify(breaks, never()).autoClear(eq(10L), any(), anyString(), anyString(), any());
        verify(breaks, never()).autoClear(eq(11L), any(), anyString(), anyString(), any());
        verify(breaks, never()).autoClear(eq(13L), any(), anyString(), anyString(), any());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<NewBreak>> inserted = ArgumentCaptor.forClass(List.class);
        verify(breaks, times(2)).insertBreaks(eq(RUN), inserted.capture(), eq("recon"), eq(now));
        assertThat(inserted.getAllValues().get(0)).isEmpty();
        assertThat(inserted.getAllValues().get(1))
                .extracting(nb -> nb.draft().type())
                .containsExactly(BreakType.SUSPENSE_AGED);
        verify(runs).complete(eq(RUN), any(), eq(FILE), eq(LATER), eq(now));
        assertThat(auditRows.records)
                .extracting(AuditRecord::kind)
                .containsExactly(
                        "RECON_BREAK_AUTO_CLEARED",
                        "RECON_BREAK_AUTO_CLEARED",
                        "RECON_BREAK_AUTO_CLEARED",
                        "RECON_RUN_COMPLETED");
        assertThat(auditRows.records.getFirst().detailJson())
                .isEqualTo("{\"runId\":\"" + RUN + "\",\"processorAccountId\":\"" + ACCT
                        + "\",\"breakId\":7,\"breakType\":\"PAYOUT_IN_TRANSIT\",\"resolutionCode\":\"MATCHED_LATE\"}");
        assertThat(auditRows.records.get(2).detailJson()).doesNotContain("resolutionCode");
        assertThat(auditRows.records.getLast().detailJson()).contains("\"bankRerun\":true");
    }

    @Test
    @DisplayName("a bank re-run keeps earlier bank matches and does not repeat breaks for payouts that have one")
    void rerunKeepsEarlierMatches() {
        when(runs.findRun(RUN)).thenReturn(Optional.of(run(RunStatus.COMPLETED, FILE)));
        when(settlements.findFile(FILE)).thenReturn(Optional.of(new StoredSettlementFile(FILE, ACCT, DAY, NOW, 0)));
        when(settlements.linesForFile(FILE))
                .thenReturn(List.of(
                        line(1, "txn_1", ReportingCategory.CHARGE, "mp_1", 4999, 175),
                        line(2, "txn_po", ReportingCategory.PAYOUT, null, -4824, 0)));
        when(settlements.payoutsForAccount(ACCT)).thenReturn(List.of(payout(PAYOUT, 4824)));
        when(statements.findStatement(LATER))
                .thenReturn(Optional.of(new StoredBankStatement(LATER, ACCT, "000123456789", DAY, NOW, 0, null)));
        when(statements.lines(LATER))
                .thenReturn(List.of(
                        bankLine(101, "165", Direction.CREDIT, 4824, DAY, TOKEN, "MOCKPAY " + TOKEN),
                        bankLine(102, "142", Direction.CREDIT, 2500, DAY, null, "ACH CREDIT")));
        when(runs.findMatches(RUN))
                .thenReturn(List.of(
                        new MatchResult(BreakLayer.L2, MatchRule.R2, null, null, PAYOUT, 101L, 4824, 100, Map.of())));
        when(invariants.evaluate(ACCT)).thenReturn(List.of());

        service.rerunBankLayer(RUN, LATER);

        assertThat(journal.findBySource("BANK_LINE", "101")).isEmpty();
        assertThat(journal.findBySource("BANK_LINE", "102")).isPresent();
        verify(breaks, never()).autoClear(anyLong(), any(), anyString(), anyString(), any());

        when(breaks.findOpenL2ByPayout(PAYOUT))
                .thenReturn(List.of(stored(3, BreakType.PAYOUT_AMOUNT_MISMATCH, BreakStatus.OPEN, PAYOUT, null, null)));
        when(runs.findMatches(RUN)).thenReturn(List.of());
        when(statements.lines(LATER))
                .thenReturn(List.of(bankLine(301, "165", Direction.CREDIT, 4000, DAY, TOKEN, "MOCKPAY " + TOKEN)));
        service.rerunBankLayer(RUN, LATER);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<NewBreak>> inserted = ArgumentCaptor.forClass(List.class);
        verify(breaks, times(4)).insertBreaks(eq(RUN), inserted.capture(), eq("recon"), any());
        assertThat(inserted.getAllValues().get(0))
                .extracting(nb -> nb.draft().type())
                .containsExactly(BreakType.UNEXPECTED_BANK_CREDIT);
        // The payout already has an open PAYOUT_AMOUNT_MISMATCH: the new one is not stored again.
        assertThat(inserted.getAllValues().get(2)).isEmpty();
    }

    @Test
    @DisplayName("a re-run treats lines that repeat the previous statement (a correction or resend) as reconciled")
    void rerunSkipsRepeatedLines() {
        ReconRun completed = new ReconRun(
                RUN, null, ACCT, DAY, RunStatus.COMPLETED, NOW, null, "recon", FILE, STATEMENT, Map.of(), null);
        when(runs.findRun(RUN)).thenReturn(Optional.of(completed));
        when(settlements.findFile(FILE)).thenReturn(Optional.of(new StoredSettlementFile(FILE, ACCT, DAY, NOW, 0)));
        when(settlements.linesForFile(FILE)).thenReturn(List.of());
        when(statements.findStatement(LATER))
                .thenReturn(Optional.of(new StoredBankStatement(LATER, ACCT, "000123456789", DAY, NOW, 0, null)));
        when(statements.lines(STATEMENT))
                .thenReturn(List.of(bankLine(102, "142", Direction.CREDIT, 2500, DAY, null, "ACH CREDIT")));
        BankStatementLine repeated = new BankStatementLine(
                202L, 1, "142", Direction.CREDIT, 2500, DAY, "B102", null, "ACH CREDIT CORRECTED", List.of());
        BankStatementLine changed = new BankStatementLine(
                203L, 2, "142", Direction.CREDIT, 2600, DAY, "B102", null, "ACH CREDIT", List.of());
        when(statements.lines(LATER)).thenReturn(List.of(repeated, changed));
        when(invariants.evaluate(ACCT)).thenReturn(List.of());

        service.rerunBankLayer(RUN, LATER);

        assertThat(journal.findBySource("BANK_LINE", "202")).isEmpty();
        assertThat(journal.findBySource("BANK_LINE", "203")).isPresent();
        assertThat(ReconRunService.lineKey(repeated)).isEqualTo("B102|142|2500|2026-12-24");
    }

    @Test
    @DisplayName("refreshL3 clears L3 breaks that tie again, opens new ones, and merges fresh stats without completing")
    void refreshL3() {
        ReconRun completed = new ReconRun(
                RUN, null, ACCT, DAY, RunStatus.COMPLETED, NOW, NOW, "recon", FILE, STATEMENT, Map.of(), null);
        when(runs.findRun(RUN)).thenReturn(Optional.of(completed));
        when(settlements.findFile(FILE)).thenReturn(Optional.of(new StoredSettlementFile(FILE, ACCT, DAY, NOW, 0)));
        when(settlements.linesForFile(FILE))
                .thenReturn(List.of(line(1, "txn_1", ReportingCategory.CHARGE, "mp_1", 4999, 175)));
        when(statements.findStatement(STATEMENT))
                .thenReturn(Optional.of(new StoredBankStatement(STATEMENT, ACCT, "000123456789", DAY, NOW, 0, null)));
        when(statements.lines(STATEMENT))
                .thenReturn(List.of(bankLine(101, "165", Direction.CREDIT, 4824, DAY, TOKEN, "MOCKPAY " + TOKEN)));
        when(breaks.findByRun(RUN, new BreakFilter(null, null, BreakLayer.L3)))
                .thenReturn(List.of(
                        stored(9, BreakType.CASH_VARIANCE, BreakStatus.OPEN, null, null, "EXPLAIN_CASH_VARIANCE")));
        when(invariants.evaluate(ACCT))
                .thenReturn(List.of(
                        result(InvariantCode.PROCESSOR_RECEIVABLE_TIES, InvariantStatus.FAIL, 0L, 5L),
                        result(InvariantCode.CASH_TIES_TO_BANK, InvariantStatus.PASS, 1L, 1L)));

        service.refreshL3(RUN);

        verify(breaks).autoClear(eq(9L), eq(null), eq("recon"), anyString(), eq(NOW));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<NewBreak>> opened = ArgumentCaptor.forClass(List.class);
        verify(breaks).insertBreaks(eq(RUN), opened.capture(), eq("recon"), eq(NOW));
        assertThat(opened.getValue())
                .extracting(nb -> nb.draft().type())
                .containsExactly(BreakType.CLEARING_NOT_EXPLAINED);
        ArgumentCaptor<Map<String, Long>> stats = ArgumentCaptor.captor();
        verify(runs).mergeStats(eq(RUN), stats.capture());
        assertThat(stats.getValue())
                .containsEntry("settlementLines", 1L)
                .containsEntry("bankLines", 1L)
                .containsEntry("unexplainedProcessorMinor", 5L)
                .containsEntry("bankReceivedAtEpochMs", NOW.toEpochMilli());
        verify(runs, never()).complete(any(), any(), any(), any(), any());
        assertThatThrownBy(() -> service.refreshL3(UUID.randomUUID())).isInstanceOf(ReconRunNotFoundException.class);
    }

    @Test
    @DisplayName("a bank re-run that finds the lock taken is rejected and leaves the run alone")
    void rerunLockTaken() {
        when(runs.findRun(RUN)).thenReturn(Optional.of(run(RunStatus.COMPLETED, null)));
        lockProvider.taken = true;

        assertThatThrownBy(() -> service.rerunBankLayer(RUN, LATER)).isInstanceOf(ReconRunInProgressException.class);

        verify(runs, never()).fail(any(), anyString(), any());
        verify(runs, never()).complete(any(), any(), any(), any(), any());
    }
}
