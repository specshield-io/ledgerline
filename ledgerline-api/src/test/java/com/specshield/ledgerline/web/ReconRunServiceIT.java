package com.specshield.ledgerline.web;

import static com.specshield.ledgerline.ReconSamples.ACCOUNT;
import static com.specshield.ledgerline.ReconSamples.BANK_ACCOUNT;
import static com.specshield.ledgerline.ReconSamples.DAY;
import static com.specshield.ledgerline.ReconSamples.OPENING_MINOR;
import static com.specshield.ledgerline.ReconSamples.PAYOUT_ID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.specshield.ledgerline.ReconSamples;
import com.specshield.ledgerline.application.BankStatementIngestService;
import com.specshield.ledgerline.application.BankStatementSource;
import com.specshield.ledgerline.application.BankStatementSource.BankActivity;
import com.specshield.ledgerline.application.BankStatementSource.BankStatementRequest;
import com.specshield.ledgerline.application.BreakStore;
import com.specshield.ledgerline.application.BreakStore.BreakFilter;
import com.specshield.ledgerline.application.BreakStore.StoredBreak;
import com.specshield.ledgerline.application.LedgerService;
import com.specshield.ledgerline.application.ProcessorSettlementSource;
import com.specshield.ledgerline.application.ProcessorSettlementSource.PayoutPlan;
import com.specshield.ledgerline.application.ProcessorSettlementSource.ProcessorActivity;
import com.specshield.ledgerline.application.ProcessorSettlementSource.SettlementRequest;
import com.specshield.ledgerline.application.ReconRunInProgressException;
import com.specshield.ledgerline.application.ReconRunService;
import com.specshield.ledgerline.application.ReconRunStore;
import com.specshield.ledgerline.application.ReconRunStore.ReconRun;
import com.specshield.ledgerline.application.ReconRunStore.RunStatus;
import com.specshield.ledgerline.application.SettlementIngestService;
import com.specshield.ledgerline.domain.Money;
import com.specshield.ledgerline.domain.ledger.EntrySource;
import com.specshield.ledgerline.domain.ledger.PostingRules;
import com.specshield.ledgerline.domain.recon.BankFormat;
import com.specshield.ledgerline.domain.recon.BreakStatus;
import com.specshield.ledgerline.domain.recon.BreakType;
import com.specshield.ledgerline.domain.recon.ReportingCategory;
import com.specshield.ledgerline.domain.recon.ResolutionCode;
import com.specshield.ledgerline.domain.recon.Severity;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import net.javacrumbs.shedlock.core.ClockProvider;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/**
 * Reconciliation runs end to end on PostgreSQL: generated MockPay and bank files, ingested, matched against a journal
 * booked through LedgerService, with the L3 proof and a later bank statement. Synthetic data only.
 */
@TestPropertySource(properties = "ledgerline.recon.enabled=true")
class ReconRunServiceIT extends ApiTestSupport {

    static final String TOKEN = "PO-7F3A9C21";
    static final Instant HOLIDAY = Instant.parse("2026-12-25T00:00:00Z");

    @Autowired
    ProcessorSettlementSource settlementSource;

    @Autowired
    BankStatementSource bankSource;

    @Autowired
    SettlementIngestService settlementIngest;

    @Autowired
    BankStatementIngestService bankIngest;

    @Autowired
    ReconRunService recon;

    @Autowired
    ReconRunStore runs;

    @Autowired
    BreakStore breaks;

    @Autowired
    LedgerService ledger;

    @Autowired
    LockingTaskExecutor locks;

    // ---- the synthetic day -------------------------------------------------------------------------------------

    /** The journal of the example: 3 captures at the scheduled fee, 1 refund and the bank's opening balance. */
    private void bookLedger() {
        long[] gross = {4999, 2500, 12000};
        String[] created = {"2026-12-23T14:05:00Z", "2026-12-23T16:40:00Z", "2026-12-23T19:12:00Z"};
        for (int i = 0; i < gross.length; i++) {
            ledger.post(
                    PostingRules.capture(
                            source("PAYMENT_EVENT", "evt-capture-" + i, created[i]),
                            null,
                            "mp_7f3a9c21000000000000000" + (i + 1),
                            Money.usd(gross[i]),
                            ledger.feeSchedule()),
                    "test");
        }
        ledger.post(
                PostingRules.refund(
                        source("PAYMENT_EVENT", "evt-refund-1", "2026-12-23T21:30:00Z"),
                        null,
                        "mp_7f3a9c210000000000000001",
                        Money.usd(2000)),
                "test");
        ledger.post(
                PostingRules.openingBalance(
                        source("OPENING_BALANCE", ACCOUNT, "2026-12-01T00:00:00Z"), Money.usd(OPENING_MINOR)),
                "test");
    }

    private EntrySource source(String type, String id, String at) {
        return new EntrySource(ledger.newEntryId(), type, id, ACCOUNT, Instant.parse(at));
    }

    private UUID ingestSettlement(List<ProcessorActivity> activity, PayoutPlan payout) {
        return settlementIngest
                .ingest(
                        ACCOUNT,
                        DAY,
                        settlementSource.generate(
                                new SettlementRequest(ACCOUNT, DAY, 0, activity, List.of(payout), Set.of())))
                .id();
    }

    private UUID ingestStatement(LocalDate asOf, List<BankActivity> lines) {
        return ingestStatement(asOf, OPENING_MINOR, lines);
    }

    private UUID ingestStatement(LocalDate asOf, long opening, List<BankActivity> lines) {
        return bankIngest
                .ingest(
                        ACCOUNT,
                        bankSource.generate(new BankStatementRequest(
                                ACCOUNT, BANK_ACCOUNT, asOf, BankFormat.BAI2, opening, null, lines)))
                .id();
    }

    private static BankActivity deposit(long amount, LocalDate valueDate) {
        return new BankActivity(
                "165",
                amount,
                valueDate,
                "P0000001",
                TOKEN,
                "MOCKPAY TRANSFER " + TOKEN + " LEDGERLINE DEMO",
                List.of());
    }

    private UUID execute(String scenario, UUID fileId, UUID statementId) {
        UUID run = recon.createRun(ACCOUNT, DAY, scenario, "recon:" + scenario);
        recon.execute(run, fileId, statementId);
        return run;
    }

    private List<StoredBreak> breaksOf(UUID run) {
        return breaks.findByRun(run, BreakFilter.ANY);
    }

    private long scalar(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    private long deposits() {
        return scalar(
                "select count(*) from journal_entries where entry_type = 'BANK_DEPOSIT' and payout_id = ?", PAYOUT_ID);
    }

    // ---- scenarios ---------------------------------------------------------------------------------------------

    @Test
    @DisplayName("fee drift: MockPay took 11 cents more on one charge; one FEE_MISMATCH explains 1100 and I7 ties")
    void feeDrift() {
        bookLedger();
        List<ProcessorActivity> activity = new ArrayList<>(ReconSamples.exampleActivity());
        activity.set(
                0, ReconSamples.activity(1, ReportingCategory.CHARGE, 1, "2026-12-23T14:05:00Z", 4999, 186, PAYOUT_ID));
        UUID file = ingestSettlement(activity, ReconSamples.examplePayout());
        UUID statement = ingestStatement(DAY, List.of(deposit(16832, DAY)));

        UUID run = execute("fee-drift", file, statement);

        StoredBreak fee = breaksOf(run).getFirst();
        assertThat(breaksOf(run)).hasSize(1);
        assertThat(fee.type()).isEqualTo(BreakType.FEE_MISMATCH);
        assertThat(fee.status()).isEqualTo(BreakStatus.OPEN);
        assertThat(fee.severity()).isEqualTo(Severity.SEV3);
        assertThat(fee.ownerTeam().name()).isEqualTo("ACCOUNTING");
        assertThat(fee.expectedMinor()).isEqualTo(175);
        assertThat(fee.actualMinor()).isEqualTo(186);
        assertThat(fee.ledgerEffects()).isEqualTo(Map.of("1100", -11L));
        assertThat(fee.paymentId()).isEqualTo("mp_7f3a9c210000000000000001");
        assertThat(fee.journalEntryId()).isNotNull();
        assertThat(fee.settlementLineId()).isNotNull();
        assertThat(fee.rulesTried()).singleElement().satisfies(a -> {
            assertThat(a.result()).isEqualTo("FEE_DIFFERS");
            assertThat(a.detail()).isEqualTo("expected 175, actual 186");
        });
        // Opened on the clock's day (Thursday 2026-01-15); 5 business days later.
        assertThat(fee.slaDueAt()).isEqualTo(Instant.parse("2026-01-22T23:59:59Z"));
        assertThat(breaks.findById(fee.id())).contains(fee);
        assertThat(scalar(
                        "select count(*) from recon_break_events where break_id = ? and event = 'OPENED'"
                                + " and to_status = 'OPEN' and actor = 'recon'",
                        fee.id()))
                .isEqualTo(1);
        assertThat(breaks.openEffectsByAccount(ACCOUNT)).isEqualTo(Map.of("1100", -11L));

        ReconRun stored = runs.findRun(run).orElseThrow();
        assertThat(stored.status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(stored.finishedAt()).isNotNull();
        assertThat(stored.settlementFileId()).isEqualTo(file);
        assertThat(stored.bankStatementId()).isEqualTo(statement);
        assertThat(stored.scenario()).isEqualTo("fee-drift");
        assertThat(stored.stats())
                .containsEntry("openBreaks", 1L)
                .containsEntry("openBreaksMinor", 11L)
                .containsEntry("eligibleCount", 5L)
                .containsEntry("autoMatchedCount", 4L)
                .containsEntry("autoMatchRateCountBps", 8000L)
                .containsEntry("invariantsFailed", 0L)
                .containsEntry("unexplainedProcessorMinor", 0L)
                .containsEntry("unexplainedInTransitMinor", 0L)
                .containsEntry("unexplainedCashMinor", 0L)
                .containsEntry("bankLines", 1L);
        assertThat(runs.findMatches(run))
                .extracting(m -> m.rule().name())
                .containsExactly("R1", "R1", "R1", "R2", "R3");
        assertThat(deposits()).isEqualTo(1);
        assertThat(runs.listRecent(20)).extracting(ReconRun::id).containsExactly(run);
        assertThat(jdbc.queryForList(
                        "select kind from audit_log where kind like 'RECON_RUN%' order by id", String.class))
                .containsExactly("RECON_RUN_STARTED", "RECON_RUN_COMPLETED");
        assertThat(jdbc.queryForObject("select actor from audit_log where kind = 'RECON_RUN_STARTED'", String.class))
                .isEqualTo("recon:fee-drift");
    }

    @Test
    @DisplayName("holiday: the payout is in transit, and arrives on Monday's statement: AUTO_CLEARED as MATCHED_LATE")
    void holidayInTransitThenCleared() {
        bookLedger();
        UUID file = ingestSettlement(
                ReconSamples.exampleActivity(), new PayoutPlan(PAYOUT_ID, HOLIDAY, ReconSamples.TRACE_ID, null));
        UUID thursday = ingestStatement(DAY, List.of());

        UUID run = execute("holiday-in-transit", file, thursday);

        StoredBreak transit = breaksOf(run).getFirst();
        assertThat(breaksOf(run)).hasSize(1);
        assertThat(transit.type()).isEqualTo(BreakType.PAYOUT_IN_TRANSIT);
        assertThat(transit.status()).isEqualTo(BreakStatus.IN_TRANSIT);
        assertThat(transit.severity()).isEqualTo(Severity.SEV4);
        assertThat(transit.expectedBy()).isEqualTo(LocalDate.parse("2026-12-30"));
        assertThat(transit.slaDueAt()).isEqualTo(Instant.parse("2026-12-30T23:59:59Z"));
        assertThat(transit.ledgerEffects()).isEmpty();
        assertThat(runs.findRun(run).orElseThrow().stats())
                .containsEntry("inTransitMinor", 16843L)
                .containsEntry("invariantsFailed", 0L);
        assertThat(breaks.findOpenL2ByPayout(PAYOUT_ID))
                .extracting(StoredBreak::id)
                .containsExactly(transit.id());

        UUID monday =
                ingestStatement(LocalDate.parse("2026-12-28"), List.of(deposit(16843, LocalDate.parse("2026-12-28"))));
        recon.rerunBankLayer(run, monday);

        StoredBreak cleared = breaks.findById(transit.id()).orElseThrow();
        assertThat(cleared.status()).isEqualTo(BreakStatus.AUTO_CLEARED);
        assertThat(cleared.resolutionCode()).isEqualTo(ResolutionCode.MATCHED_LATE);
        assertThat(cleared.resolvedAt()).isNotNull();
        assertThat(cleared.version()).isEqualTo(1);
        assertThat(scalar(
                        "select count(*) from recon_break_events where break_id = ? and event = 'AUTO_CLEARED'"
                                + " and from_status = 'IN_TRANSIT' and to_status = 'AUTO_CLEARED'",
                        transit.id()))
                .isEqualTo(1);
        assertThat(breaks.findOpenL2ByPayout(PAYOUT_ID)).isEmpty();
        assertThat(deposits()).isEqualTo(1);
        ReconRun after = runs.findRun(run).orElseThrow();
        assertThat(after.bankStatementId()).isEqualTo(monday);
        assertThat(after.stats())
                .containsEntry("openBreaks", 0L)
                .containsEntry("inTransitMinor", 0L)
                .containsEntry("invariantsFailed", 0L);
        assertThat(runs.findMatches(run)).extracting(m -> m.rule().name()).contains("R2");
        assertThat(scalar("select count(*) from audit_log where kind = 'RECON_BREAK_AUTO_CLEARED' and actor = 'recon'"))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("holiday: a statement after the window without the deposit escalates it to PAYOUT_OVERDUE")
    void holidayOverdue() {
        bookLedger();
        UUID file = ingestSettlement(
                ReconSamples.exampleActivity(), new PayoutPlan(PAYOUT_ID, HOLIDAY, ReconSamples.TRACE_ID, null));
        UUID run = execute("holiday-in-transit", file, ingestStatement(DAY, List.of()));
        long id = breaksOf(run).getFirst().id();

        recon.rerunBankLayer(run, ingestStatement(LocalDate.parse("2026-12-31"), List.of()));

        StoredBreak overdue = breaks.findById(id).orElseThrow();
        assertThat(overdue.type()).isEqualTo(BreakType.PAYOUT_OVERDUE);
        assertThat(overdue.status()).isEqualTo(BreakStatus.OPEN);
        assertThat(overdue.severity()).isEqualTo(Severity.SEV2);
        assertThat(scalar("select count(*) from recon_break_events where break_id = ? and event = 'ESCALATED'", id))
                .isEqualTo(1);
        assertThat(breaksOf(run)).hasSize(1);
        assertThatThrownBy(() -> breaks.escalateToOverdue(id, Instant.now(), "recon", null, Instant.now()))
                .hasMessageContaining("not IN_TRANSIT");
        breaks.autoClear(id, ResolutionCode.MATCHED_LATE, "recon", null, Instant.now());
        assertThatThrownBy(() -> breaks.autoClear(id, null, "recon", null, Instant.now()))
                .hasMessageContaining("not open");
    }

    @Test
    @DisplayName("an unexplained ledger difference opens an L3 break, which a re-run clears once it ties")
    void l3() {
        bookLedger();
        UUID file = ingestSettlement(ReconSamples.exampleActivity(), ReconSamples.examplePayout());
        // The bank shows 1.00 less opening cash than the journal: I9 fails.
        UUID statement = ingestStatement(DAY, OPENING_MINOR - 100, List.of(deposit(16843, DAY)));

        UUID run = execute("cash-variance", file, statement);

        StoredBreak cash = breaksOf(run).getFirst();
        assertThat(breaksOf(run)).hasSize(1);
        assertThat(cash.type()).isEqualTo(BreakType.CASH_VARIANCE);
        assertThat(cash.severity()).isEqualTo(Severity.SEV1);
        assertThat(cash.expectedMinor()).isEqualTo(OPENING_MINOR - 100 + 16843);
        assertThat(cash.actualMinor()).isEqualTo(OPENING_MINOR + 16843);
        assertThat(runs.findRun(run).orElseThrow().stats()).containsEntry("unexplainedCashMinor", 100L);

        // Monday's statement opens at the journal's cash, so I9 ties again.
        UUID monday = ingestStatement(LocalDate.parse("2026-12-28"), OPENING_MINOR + 16843, List.of());
        recon.rerunBankLayer(run, monday);

        assertThat(breaks.findById(cash.id()).orElseThrow().status()).isEqualTo(BreakStatus.AUTO_CLEARED);
        assertThat(breaks.findById(cash.id()).orElseThrow().resolutionCode()).isNull();
        assertThat(runs.findRun(run).orElseThrow().stats()).containsEntry("unexplainedCashMinor", 0L);
    }

    @Test
    @DisplayName("a run that finds the account's lock held is rejected and FAILED, and posts nothing")
    void lockHeld() throws Exception {
        bookLedger();
        UUID file = ingestSettlement(ReconSamples.exampleActivity(), ReconSamples.examplePayout());
        UUID statement = ingestStatement(DAY, List.of(deposit(16843, DAY)));
        UUID blocked = recon.createRun(ACCOUNT, DAY, "clean-day", "recon:clean-day");
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<?> holder = pool.submit(() -> locks.executeWithLock(
                    (Runnable) () -> {
                        held.countDown();
                        try {
                            release.await(30, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    },
                    new LockConfiguration(
                            ClockProvider.now(), "recon-run-" + ACCOUNT, Duration.ofMinutes(1), Duration.ZERO)));
            assertThat(held.await(10, TimeUnit.SECONDS)).isTrue();

            assertThatThrownBy(() -> recon.execute(blocked, file, statement))
                    .isInstanceOf(ReconRunInProgressException.class);

            release.countDown();
            holder.get(10, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        ReconRun failed = runs.findRun(blocked).orElseThrow();
        assertThat(failed.status()).isEqualTo(RunStatus.FAILED);
        assertThat(failed.failureDetail()).isEqualTo("another reconciliation run for " + ACCOUNT + " is in progress");
        assertThat(deposits()).isZero();
        assertThat(scalar("select count(*) from audit_log where kind = 'RECON_RUN_FAILED'"))
                .isEqualTo(1);

        UUID next = execute("clean-day", file, statement);
        assertThat(runs.findRun(next).orElseThrow().status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(deposits()).isEqualTo(1);
    }

    @Test
    @DisplayName("two runs of one account at once do not interleave: no duplicate BANK_DEPOSIT, each run accounted for")
    void concurrentRuns() throws Exception {
        bookLedger();
        UUID file = ingestSettlement(ReconSamples.exampleActivity(), ReconSamples.examplePayout());
        UUID statement = ingestStatement(DAY, List.of(deposit(16843, DAY)));
        UUID first = recon.createRun(ACCOUNT, DAY, "clean-day", "recon:clean-day");
        UUID second = recon.createRun(ACCOUNT, DAY, "clean-day", "recon:clean-day");
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<String>> outcomes = new ArrayList<>();
            for (UUID run : List.of(first, second)) {
                outcomes.add(pool.submit(() -> {
                    start.await();
                    try {
                        recon.execute(run, file, statement);
                        return "COMPLETED";
                    } catch (ReconRunInProgressException e) {
                        return "REJECTED";
                    }
                }));
            }
            start.countDown();
            List<String> results = new ArrayList<>();
            for (Future<String> outcome : outcomes) {
                results.add(outcome.get(60, TimeUnit.SECONDS));
            }
            assertThat(results).contains("COMPLETED").allMatch(r -> r.equals("COMPLETED") || r.equals("REJECTED"));
            for (int i = 0; i < 2; i++) {
                ReconRun run = runs.findRun(List.of(first, second).get(i)).orElseThrow();
                assertThat(run.status())
                        .isEqualTo(results.get(i).equals("COMPLETED") ? RunStatus.COMPLETED : RunStatus.FAILED);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(deposits()).isEqualTo(1);
        assertThat(scalar("select count(*) from recon_breaks")).isZero();
    }
}
