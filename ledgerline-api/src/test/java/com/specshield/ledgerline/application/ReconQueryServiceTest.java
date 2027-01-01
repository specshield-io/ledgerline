package com.specshield.ledgerline.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.specshield.ledgerline.ReconSamples;
import com.specshield.ledgerline.application.BankStatementStore.RawStatement;
import com.specshield.ledgerline.application.BankStatementStore.StoredBankStatement;
import com.specshield.ledgerline.application.BreakStore.BreakEvent;
import com.specshield.ledgerline.application.BreakStore.BreakFilter;
import com.specshield.ledgerline.application.BreakStore.StoredBreak;
import com.specshield.ledgerline.application.ReconRunStore.ReconRun;
import com.specshield.ledgerline.application.ReconRunStore.RunStatus;
import com.specshield.ledgerline.application.ReconRunStore.Signoff;
import com.specshield.ledgerline.application.SettlementStore.RawFile;
import com.specshield.ledgerline.domain.Money;
import com.specshield.ledgerline.domain.ledger.EntrySource;
import com.specshield.ledgerline.domain.ledger.FeeSchedule;
import com.specshield.ledgerline.domain.ledger.PostingRules;
import com.specshield.ledgerline.domain.recon.BankFormat;
import com.specshield.ledgerline.domain.recon.BankStatementLine;
import com.specshield.ledgerline.domain.recon.BreakLayer;
import com.specshield.ledgerline.domain.recon.BreakStatus;
import com.specshield.ledgerline.domain.recon.BreakType;
import com.specshield.ledgerline.domain.recon.Direction;
import com.specshield.ledgerline.domain.recon.MatchCandidate;
import com.specshield.ledgerline.domain.recon.MatchResult;
import com.specshield.ledgerline.domain.recon.MatchRule;
import com.specshield.ledgerline.domain.recon.ReconScenario;
import com.specshield.ledgerline.domain.recon.ReconcilingItem;
import com.specshield.ledgerline.domain.recon.ResolutionCode;
import com.specshield.ledgerline.domain.recon.ScenarioDatasets;
import com.specshield.ledgerline.domain.recon.SettlementLine;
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

class ReconQueryServiceTest {

    static final UUID RUN = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-0000000000e1");
    static final UUID FILE = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-0000000000e2");
    static final UUID STATEMENT = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-0000000000e3");
    static final String ACCT = "mp_acct_0a1b2c3d";
    static final Instant NOW = Instant.parse("2026-12-30T12:00:00Z");
    static final Instant OPENED = Instant.parse("2026-12-24T08:00:00Z");

    final InMemory.Journal journal = new InMemory.Journal();
    final ReconRunStore runs = mock(ReconRunStore.class);
    final BreakStore breaks = mock(BreakStore.class);
    final SettlementStore settlements = mock(SettlementStore.class);
    final BankStatementStore statements = mock(BankStatementStore.class);
    final ReconScenarioService scenarios = mock(ReconScenarioService.class);
    final ReconQueryService service = new ReconQueryService(
            runs,
            breaks,
            settlements,
            statements,
            journal,
            scenarios,
            ReconSamples.calendar(),
            ReconSamples.properties(),
            Clock.fixed(NOW, ZoneOffset.UTC));

    static ReconRun run(RunStatus status, String scenario, UUID file, UUID statement, Map<String, Long> stats) {
        return new ReconRun(
                RUN, scenario, ACCT, ReconSamples.DAY, status, OPENED, null, "recon:x", file, statement, stats, null);
    }

    static StoredBreak stored(
            long id,
            BreakType type,
            BreakStatus status,
            UUID entryId,
            List<MatchCandidate> candidates,
            Instant resolvedAt) {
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
                "po_x",
                entryId,
                null,
                null,
                500L,
                null,
                Map.of(),
                OPENED,
                LocalDate.parse("2026-12-29"),
                Instant.parse("2026-12-28T23:59:59Z"),
                null,
                candidates,
                List.of(),
                resolvedAt == null ? null : ResolutionCode.MATCHED_LATE,
                resolvedAt,
                0);
    }

    private UUID capture(int n, String at) {
        UUID id = UUID.nameUUIDFromBytes(("capture-" + n).getBytes());
        journal.insertIfAbsent(
                PostingRules.capture(
                        new EntrySource(id, "RECON_SEED", "c" + n, ACCT, Instant.parse(at)),
                        null,
                        "mp_" + n,
                        Money.usd(1000),
                        Money.usd(59)),
                "test",
                NOW);
        return id;
    }

    static MatchResult r1(UUID entry, String payoutId) {
        return new MatchResult(BreakLayer.L1, MatchRule.R1, entry, 1L, payoutId, null, 941, 100, Map.of());
    }

    @Test
    @DisplayName("recent runs are the latest 20")
    void recent() {
        ReconRun r = run(RunStatus.RUNNING, null, null, null, Map.of());
        when(runs.listRecent(20)).thenReturn(List.of(r));

        assertThat(service.recentRuns()).containsExactly(r);
    }

    @Test
    @DisplayName("a run's detail names its files and bank days and lists its reconciling items")
    void detail() {
        ReconRun r = run(
                RunStatus.COMPLETED,
                "holiday-in-transit",
                FILE,
                STATEMENT,
                Map.of(ReconRunService.BANK_DAYS_DELIVERED, 2L));
        when(runs.findRun(RUN)).thenReturn(Optional.of(r));
        when(settlements.rawFile(FILE)).thenReturn(Optional.of(new RawFile("s.csv", "x")));
        when(statements.rawStatement(STATEMENT))
                .thenReturn(Optional.of(new RawStatement("b.bai2", BankFormat.BAI2, "y")));
        when(statements.findStatement(STATEMENT))
                .thenReturn(Optional.of(new StoredBankStatement(
                        STATEMENT, ACCT, "000123456789", LocalDate.parse("2026-12-28"), NOW, 0, null)));
        when(scenarios.dataset(ReconScenario.HOLIDAY_IN_TRANSIT, ACCT))
                .thenReturn(ScenarioDatasets.build(
                        ReconScenario.HOLIDAY_IN_TRANSIT,
                        ACCT,
                        ReconSamples.DAY,
                        FeeSchedule.DEFAULT,
                        1500,
                        1_500_000,
                        "000123456789",
                        ReconSamples.calendar()));
        Signoff signoff = new Signoff("operator:a", NOW, null, null, null);
        when(runs.findSignoff(RUN)).thenReturn(Optional.of(signoff));
        UUID unsettled = capture(1, "2026-12-23T22:15:00Z");
        UUID settled = capture(2, "2026-12-23T22:30:00Z");
        UUID broken = capture(3, "2026-12-23T22:40:00Z");
        UUID before = capture(4, "2026-12-23T21:59:59Z");
        UUID absent = capture(5, "2026-12-23T22:00:00Z");
        journal.insertIfAbsent(
                PostingRules.payout(
                        new EntrySource(UUID.randomUUID(), "SETTLEMENT_PAYOUT", "po_x", ACCT, NOW),
                        "po_x",
                        Money.usd(1)),
                "test",
                NOW);
        when(runs.findMatches(RUN)).thenReturn(List.of(r1(unsettled, null), r1(settled, "po_a"), r1(before, null)));
        when(breaks.findByRun(RUN, BreakFilter.ANY))
                .thenReturn(List.of(
                        stored(1, BreakType.PAYOUT_IN_TRANSIT, BreakStatus.IN_TRANSIT, null, List.of(), null),
                        stored(2, BreakType.FEE_MISMATCH, BreakStatus.OPEN, broken, List.of(), null)));

        ReconQueryService.RunDetail d = service.detail(RUN);

        assertThat(d.run()).isEqualTo(r);
        assertThat(d.settlementFileName()).isEqualTo("s.csv");
        assertThat(d.bankFileName()).isEqualTo("b.bai2");
        assertThat(d.bankFormat()).isEqualTo(BankFormat.BAI2);
        assertThat(d.bankStatementAsOf()).isEqualTo(LocalDate.parse("2026-12-28"));
        assertThat(d.bankDaysDelivered()).isEqualTo(2);
        assertThat(d.bankDaysTotal()).isEqualTo(2);
        assertThat(d.signoff()).isEqualTo(signoff);
        LocalDate monday = LocalDate.parse("2026-12-28");
        assertThat(d.reconcilingItems())
                .containsExactly(
                        new ReconcilingItem("CAPTURED_AFTER_CUTOFF", "mp_1", 941, monday),
                        new ReconcilingItem("CAPTURED_AFTER_CUTOFF", "mp_5", 941, monday),
                        new ReconcilingItem("IN_TRANSIT", "po_x", 500, LocalDate.parse("2026-12-29")));
        assertThat(absent).isNotNull();
    }

    @Test
    @DisplayName("a running run without files has no names, totals or reconciling items yet")
    void detailEmpty() {
        when(runs.findRun(RUN)).thenReturn(Optional.of(run(RunStatus.RUNNING, null, null, null, Map.of())));

        ReconQueryService.RunDetail d = service.detail(RUN);

        assertThat(d.settlementFileName()).isNull();
        assertThat(d.bankFileName()).isNull();
        assertThat(d.bankFormat()).isNull();
        assertThat(d.bankStatementAsOf()).isNull();
        assertThat(d.bankDaysDelivered()).isZero();
        assertThat(d.bankDaysTotal()).isNull();
        assertThat(d.reconcilingItems()).isEmpty();
        assertThat(d.signoff()).isEqualTo(new Signoff(null, null, null, null, null));
        assertThatThrownBy(() -> service.detail(UUID.randomUUID())).isInstanceOf(ReconRunNotFoundException.class);
    }

    @Test
    @DisplayName("break rows carry business-day age, bucket, SLA state and the best candidate's score")
    void breakViews() {
        when(runs.findRun(RUN)).thenReturn(Optional.of(run(RunStatus.COMPLETED, null, null, null, Map.of())));
        BreakFilter filter = new BreakFilter(null, BreakType.AMBIGUOUS_MATCH, null);
        List<MatchCandidate> candidates = List.of(
                new MatchCandidate("1", 1, ReconSamples.DAY, 70, List.of()),
                new MatchCandidate("2", 1, ReconSamples.DAY, 80, List.of()));
        when(breaks.findByRun(RUN, filter))
                .thenReturn(List.of(
                        stored(1, BreakType.AMBIGUOUS_MATCH, BreakStatus.OPEN, null, candidates, null),
                        stored(
                                2,
                                BreakType.AMBIGUOUS_MATCH,
                                BreakStatus.AUTO_CLEARED,
                                null,
                                List.of(),
                                Instant.parse("2026-12-28T10:00:00Z"))));

        List<ReconQueryService.BreakView> views = service.breaks(RUN, filter);

        ReconQueryService.BreakView open = views.get(0);
        assertThat(open.ageBusinessDays()).isEqualTo(3);
        assertThat(open.agingBucket()).isEqualTo("2-3");
        assertThat(open.slaBreached()).isTrue();
        assertThat(open.topCandidateScore()).isEqualTo(80);
        ReconQueryService.BreakView closed = views.get(1);
        assertThat(closed.ageBusinessDays()).isEqualTo(1);
        assertThat(closed.agingBucket()).isEqualTo("0-1");
        assertThat(closed.slaBreached()).isFalse();
        assertThat(closed.topCandidateScore()).isNull();
        assertThatThrownBy(() -> service.breaks(UUID.randomUUID(), BreakFilter.ANY))
                .isInstanceOf(ReconRunNotFoundException.class);
    }

    @Test
    @DisplayName("a break's detail has its journal entry, settlement line, bank line and history")
    void breakDetail() {
        UUID entry = capture(7, "2026-12-23T10:00:00Z");
        StoredBreak b = new StoredBreak(
                9,
                RUN,
                BreakLayer.L1,
                BreakType.FEE_MISMATCH,
                BreakType.FEE_MISMATCH.defaultSeverity(),
                BreakStatus.OPEN,
                BreakType.FEE_MISMATCH.owner(),
                null,
                "mp_7",
                null,
                entry,
                11L,
                12L,
                59L,
                70L,
                Map.of("1100", -11L),
                OPENED,
                null,
                NOW,
                null,
                List.of(),
                List.of(),
                null,
                null,
                0);
        when(breaks.findById(9)).thenReturn(Optional.of(b));
        SettlementLine line = new SettlementLine(
                11L,
                1,
                "txn_1",
                null,
                null,
                com.specshield.ledgerline.domain.recon.ReportingCategory.CHARGE,
                "mp_7",
                null,
                1000,
                70,
                930,
                OPENED,
                ReconSamples.DAY,
                "d",
                null,
                null);
        when(settlements.findLine(11)).thenReturn(Optional.of(line));
        BankStatementLine bank = new BankStatementLine(
                12L, 1, "698", Direction.DEBIT, 100, ReconSamples.DAY, "B1", null, "FEE", List.of());
        when(statements.findLine(12)).thenReturn(Optional.of(bank));
        List<BreakEvent> events = List.of(new BreakEvent("OPENED", null, "OPEN", "recon", null, OPENED));
        when(breaks.events(9)).thenReturn(events);

        ReconQueryService.BreakDetail d = service.breakDetail(9);

        assertThat(d.view().stored()).isEqualTo(b);
        assertThat(d.entry().id()).isEqualTo(entry);
        assertThat(d.ledgerItem().feeMinor()).isEqualTo(59);
        assertThat(d.ledgerItem().netMinor()).isEqualTo(941);
        assertThat(d.settlementLine()).isEqualTo(line);
        assertThat(d.bankLine()).isEqualTo(bank);
        assertThat(d.events()).isEqualTo(events);
        assertThatThrownBy(() -> service.breakDetail(10)).isInstanceOf(ReconBreakNotFoundException.class);

        StoredBreak bare = stored(13, BreakType.PAYOUT_OVERDUE, BreakStatus.OPEN, null, List.of(), null);
        when(breaks.findById(13)).thenReturn(Optional.of(bare));
        ReconQueryService.BreakDetail empty = service.breakDetail(13);
        assertThat(empty.entry()).isNull();
        assertThat(empty.ledgerItem()).isNull();
        assertThat(empty.settlementLine()).isNull();
        assertThat(empty.bankLine()).isNull();

        UUID deposit = UUID.randomUUID();
        journal.insertIfAbsent(
                PostingRules.bankDeposit(new EntrySource(deposit, "BANK_LINE", "1", ACCT, NOW), "po_x", Money.usd(5)),
                "test",
                NOW);
        StoredBreak onDeposit = stored(14, BreakType.PAYOUT_OVERDUE, BreakStatus.OPEN, deposit, List.of(), null);
        when(breaks.findById(14)).thenReturn(Optional.of(onDeposit));
        ReconQueryService.BreakDetail deposited = service.breakDetail(14);
        assertThat(deposited.entry().id()).isEqualTo(deposit);
        assertThat(deposited.ledgerItem()).isNull();
    }

    @Test
    @DisplayName("files are served as received: settlement CSV, BAI2 as text, bank CSV as CSV")
    void files() {
        when(runs.findRun(RUN)).thenReturn(Optional.of(run(RunStatus.COMPLETED, null, FILE, STATEMENT, Map.of())));
        when(settlements.rawFile(FILE)).thenReturn(Optional.of(new RawFile("s.csv", "header\n")));
        when(statements.rawStatement(STATEMENT))
                .thenReturn(Optional.of(new RawStatement("b.bai2", BankFormat.BAI2, "01,\n")));

        assertThat(service.settlementFile(RUN))
                .isEqualTo(new ReconQueryService.FileContent("s.csv", "text/csv", "header\n"));
        assertThat(service.bankFile(RUN)).isEqualTo(new ReconQueryService.FileContent("b.bai2", "text/plain", "01,\n"));

        when(statements.rawStatement(STATEMENT))
                .thenReturn(Optional.of(new RawStatement("b.csv", BankFormat.CSV, "Posting Date\n")));
        assertThat(service.bankFile(RUN).mediaType()).isEqualTo("text/csv");

        when(settlements.rawFile(FILE)).thenReturn(Optional.empty());
        when(statements.rawStatement(STATEMENT)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.settlementFile(RUN)).isInstanceOf(ReconFileNotFoundException.class);
        assertThatThrownBy(() -> service.bankFile(RUN)).isInstanceOf(ReconFileNotFoundException.class);

        when(runs.findRun(RUN)).thenReturn(Optional.of(run(RunStatus.RUNNING, null, null, null, Map.of())));
        assertThatThrownBy(() -> service.settlementFile(RUN))
                .isInstanceOf(ReconFileNotFoundException.class)
                .hasMessageContaining("no settlement file");
        assertThatThrownBy(() -> service.bankFile(RUN))
                .isInstanceOf(ReconFileNotFoundException.class)
                .hasMessageContaining("no bank statement");
    }
}
