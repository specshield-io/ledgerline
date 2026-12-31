package com.specshield.ledgerline.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.specshield.ledgerline.ReconSamples;
import com.specshield.ledgerline.application.BankStatementSource.BankStatementRequest;
import com.specshield.ledgerline.application.BankStatementSource.GeneratedBankStatement;
import com.specshield.ledgerline.application.BankStatementStore.RawStatement;
import com.specshield.ledgerline.application.ProcessorSettlementSource.GeneratedSettlement;
import com.specshield.ledgerline.application.ProcessorSettlementSource.SettlementRequest;
import com.specshield.ledgerline.application.ReconRunStore.ReconRun;
import com.specshield.ledgerline.application.ReconRunStore.RunStatus;
import com.specshield.ledgerline.domain.OrderIds;
import com.specshield.ledgerline.domain.ledger.FeeSchedule;
import com.specshield.ledgerline.domain.recon.BankFormat;
import com.specshield.ledgerline.domain.recon.ReconScenario;
import com.specshield.ledgerline.domain.recon.ScenarioDataset;
import com.specshield.ledgerline.domain.recon.ScenarioDatasets;
import com.specshield.ledgerline.domain.recon.UnknownReconScenarioException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

class ReconScenarioServiceTest {

    static final UUID RUN = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-0000000000d1");
    static final UUID FILE = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-0000000000d2");
    static final UUID STATEMENT = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-0000000000d3");
    static final UUID NEXT = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-0000000000d4");
    static final String ACCT = "mp_acct_0000002a";

    /** Runs submitted work at once, on the calling thread. */
    static final class Inline extends AbstractExecutorService {
        @Override
        public void execute(Runnable command) {
            command.run();
        }

        @Override
        public void shutdown() {}

        @Override
        public List<Runnable> shutdownNow() {
            return List.of();
        }

        @Override
        public boolean isShutdown() {
            return false;
        }

        @Override
        public boolean isTerminated() {
            return false;
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) {
            return true;
        }
    }

    final Clock clock = Clock.fixed(Instant.parse("2027-01-01T00:00:00Z"), ZoneOffset.UTC);

    @SuppressWarnings("unchecked")
    final ObjectProvider<ProcessorSettlementSource> settlementSources = mock(ObjectProvider.class);

    @SuppressWarnings("unchecked")
    final ObjectProvider<BankStatementSource> bankSources = mock(ObjectProvider.class);

    final ProcessorSettlementSource settlement = mock(ProcessorSettlementSource.class);
    final BankStatementSource bank = mock(BankStatementSource.class);
    final ReconDatasetSeeder seeder = mock(ReconDatasetSeeder.class);
    final SettlementIngestService settlementIngest = mock(SettlementIngestService.class);
    final BankStatementIngestService bankIngest = mock(BankStatementIngestService.class);
    final ReconRunService recon = mock(ReconRunService.class);
    final ReconRunStore runs = mock(ReconRunStore.class);
    final BankStatementStore statements = mock(BankStatementStore.class);
    final LedgerService ledger = new LedgerService(
            new InMemory.Journal(),
            new LedgerProperties("mp_acct_live", 290, 30),
            FeeSchedule.DEFAULT,
            new OrderIds(clock, new SplittableRandom(1)),
            clock);
    final ReconScenarioService service = new ReconScenarioService(
            settlementSources,
            bankSources,
            seeder,
            settlementIngest,
            bankIngest,
            recon,
            runs,
            statements,
            ledger,
            ReconSamples.calendar(),
            ReconSamples.properties(),
            new java.util.random.RandomGenerator() {
                @Override
                public long nextLong() {
                    return 42;
                }

                @Override
                public int nextInt() {
                    return 42;
                }
            },
            new Inline());

    final GeneratedSettlement files = new GeneratedSettlement("s.csv", "itemized", "balance");
    final GeneratedBankStatement statementFile = new GeneratedBankStatement("b.bai2", BankFormat.BAI2, "01,...");

    void available() {
        when(settlementSources.getIfAvailable()).thenReturn(settlement);
        when(bankSources.getIfAvailable()).thenReturn(bank);
        when(settlement.generate(any())).thenReturn(files);
        when(bank.generate(any())).thenReturn(statementFile);
        when(settlementIngest.ingest(eq(ACCT), eq(ReconSamples.DAY), eq(files)))
                .thenReturn(new IngestResult(IngestResult.Outcome.INGESTED, FILE, 1, 1, null));
        when(bankIngest.ingest(eq(ACCT), any()))
                .thenReturn(new IngestResult(IngestResult.Outcome.INGESTED, STATEMENT, 1, 0, null));
        when(recon.createRun(any(), any(), any(), any())).thenReturn(RUN);
    }

    ScenarioDataset dataset(ReconScenario s) {
        return ScenarioDatasets.build(
                s,
                ACCT,
                ReconSamples.DAY,
                FeeSchedule.DEFAULT,
                1500,
                1_500_000,
                "000123456789",
                ReconSamples.calendar());
    }

    static ReconRun run(RunStatus status, String scenario, UUID statementId, Map<String, Long> stats) {
        return new ReconRun(
                RUN,
                scenario,
                ACCT,
                ReconSamples.DAY,
                status,
                Instant.EPOCH,
                null,
                "recon:x",
                FILE,
                statementId,
                stats,
                null);
    }

    @Test
    @DisplayName("start records the run, then seeds, generates, ingests and executes it")
    void start() {
        available();

        ReconScenarioService.RunAccepted accepted = service.start("fee-drift", null, "recon:fee-drift");

        assertThat(accepted).isEqualTo(new ReconScenarioService.RunAccepted(RUN, "fee-drift", ACCT, RunStatus.RUNNING));
        verify(recon).createRun(ACCT, ReconSamples.DAY, "fee-drift", "recon:fee-drift");
        ScenarioDataset ds = dataset(ReconScenario.FEE_DRIFT);
        verify(seeder).seed(ds, "fee-drift");
        verify(settlement)
                .generate(new SettlementRequest(
                        ACCT, ReconSamples.DAY, 0, ds.activity(), ds.payouts(), ds.duplicateBalanceTransactionIds()));
        ArgumentCaptor<BankStatementRequest> request = ArgumentCaptor.captor();
        verify(bank).generate(request.capture());
        assertThat(request.getValue())
                .isEqualTo(new BankStatementRequest(
                        ACCT,
                        "000123456789",
                        ReconSamples.DAY,
                        BankFormat.BAI2,
                        1_500_000,
                        1,
                        ds.bankDays().getFirst().lines()));
        verify(bankIngest).ingest(ACCT, statementFile);
        verify(recon).recordBankDaysDelivered(RUN, 1);
        verify(recon).execute(RUN, FILE, STATEMENT);
        verify(recon, never()).markFailed(any(), any());
    }

    @Test
    @DisplayName("start uses the requested bank format")
    void format() {
        available();

        service.start("clean-day", BankFormat.CSV, "recon:clean-day");

        ArgumentCaptor<BankStatementRequest> request = ArgumentCaptor.captor();
        verify(bank).generate(request.capture());
        assertThat(request.getValue().format()).isEqualTo(BankFormat.CSV);
    }

    @Test
    @DisplayName("a failure before matching marks the run FAILED and does not execute it")
    void preparationFails() {
        available();
        IllegalStateException boom = new IllegalStateException("seed failed");
        doThrow(boom).when(seeder).seed(any(), any());

        service.start("clean-day", null, "recon:clean-day");

        verify(recon).markFailed(RUN, boom);
        verify(recon, never()).execute(any(), any(), any());
        verify(recon, never()).recordBankDaysDelivered(any(), anyInt());
    }

    @Test
    @DisplayName("a failing execute is left to the run service, which records it")
    void executeFails() {
        available();
        doThrow(new IllegalStateException("lock")).when(recon).execute(RUN, FILE, STATEMENT);

        service.start("clean-day", null, "recon:clean-day");

        verify(recon, never()).markFailed(any(), any());
    }

    @Test
    @DisplayName("an unknown slug is 404 and missing generators 503, before anything is recorded")
    void refused() {
        assertThatThrownBy(() -> service.start("good-day", null, "recon:good-day"))
                .isInstanceOf(UnknownReconScenarioException.class);
        assertThatThrownBy(() -> service.start("clean-day", null, "recon:clean-day"))
                .isInstanceOf(ReconUnavailableException.class);
        when(settlementSources.getIfAvailable()).thenReturn(settlement);
        assertThatThrownBy(() -> service.start("clean-day", null, "recon:clean-day"))
                .isInstanceOf(ReconUnavailableException.class);
        when(settlementSources.getIfAvailable()).thenReturn(null);
        when(bankSources.getIfAvailable()).thenReturn(bank);
        assertThatThrownBy(() -> service.start("clean-day", null, "recon:clean-day"))
                .isInstanceOf(ReconUnavailableException.class);
        verify(recon, never()).createRun(any(), any(), any(), any());
    }

    @Test
    @DisplayName("the next bank day is generated with the previous closing as opening and reconciled")
    void advance() {
        available();
        when(runs.findRun(RUN))
                .thenReturn(Optional.of(run(
                        RunStatus.COMPLETED,
                        "holiday-in-transit",
                        STATEMENT,
                        Map.of(ReconRunService.BANK_DAYS_DELIVERED, 1L))));
        when(statements.rawStatement(STATEMENT))
                .thenReturn(Optional.of(new RawStatement("b.csv", BankFormat.CSV, "Posting Date,...")));
        when(bankIngest.ingest(eq(ACCT), any()))
                .thenReturn(new IngestResult(IngestResult.Outcome.INGESTED, NEXT, 1, 0, null));

        ReconScenarioService.BankDayDelivered delivered = service.advanceBankDay(RUN);

        assertThat(delivered)
                .isEqualTo(new ReconScenarioService.BankDayDelivered(RUN, 2, IngestResult.Outcome.INGESTED, NEXT));
        ScenarioDataset ds = dataset(ReconScenario.HOLIDAY_IN_TRANSIT);
        ArgumentCaptor<BankStatementRequest> request = ArgumentCaptor.captor();
        verify(bank).generate(request.capture());
        assertThat(request.getValue().asOfDate()).isEqualTo(ds.bankDays().get(1).asOf());
        assertThat(request.getValue().format()).isEqualTo(BankFormat.CSV);
        assertThat(request.getValue().openingMinor()).isEqualTo(ScenarioDatasets.openingOf(ds, 1, 1_500_000));
        assertThat(request.getValue().lines()).isEqualTo(ds.bankDays().get(1).lines());
        verify(recon).recordBankDaysDelivered(RUN, 2);
        verify(recon).rerunBankLayer(RUN, NEXT);
    }

    @Test
    @DisplayName("a resend delivers the previous bytes again; as a duplicate it is not reconciled")
    void resend() {
        available();
        when(runs.findRun(RUN))
                .thenReturn(Optional.of(run(RunStatus.COMPLETED, "bank-file-resend", STATEMENT, Map.of())));
        RawStatement previous = new RawStatement("synthetic_bank_000123456789_20261224.bai2", BankFormat.BAI2, "01,x");
        when(statements.rawStatement(STATEMENT)).thenReturn(Optional.of(previous));
        when(bankIngest.ingest(eq(ACCT), any())).thenReturn(IngestResult.duplicate(STATEMENT));

        ReconScenarioService.BankDayDelivered delivered = service.advanceBankDay(RUN);

        assertThat(delivered.outcome()).isEqualTo(IngestResult.Outcome.DUPLICATE);
        assertThat(delivered.bankDaysDelivered()).isEqualTo(2);
        verify(bankIngest)
                .ingest(ACCT, new GeneratedBankStatement(previous.fileName(), previous.format(), previous.content()));
        verify(bank, never()).generate(any());
        verify(recon).recordBankDaysDelivered(RUN, 2);
        verify(recon, never()).rerunBankLayer(any(), any());
    }

    @Test
    @DisplayName("advancing is refused for unknown, running, failed or finished runs, and without the generator")
    void advanceRefused() {
        assertThatThrownBy(() -> service.advanceBankDay(RUN)).isInstanceOf(ReconRunNotFoundException.class);

        when(runs.findRun(RUN)).thenReturn(Optional.of(run(RunStatus.RUNNING, "clean-day", STATEMENT, Map.of())));
        assertThatThrownBy(() -> service.advanceBankDay(RUN)).isInstanceOf(ReconRunInProgressException.class);

        when(runs.findRun(RUN)).thenReturn(Optional.of(run(RunStatus.FAILED, "clean-day", STATEMENT, Map.of())));
        assertThatThrownBy(() -> service.advanceBankDay(RUN))
                .isInstanceOf(ReconBankDayUnavailableException.class)
                .hasMessageContaining("is FAILED");

        when(runs.findRun(RUN)).thenReturn(Optional.of(run(RunStatus.COMPLETED, null, STATEMENT, Map.of())));
        assertThatThrownBy(() -> service.advanceBankDay(RUN)).isInstanceOf(ReconBankDayUnavailableException.class);

        when(runs.findRun(RUN)).thenReturn(Optional.of(run(RunStatus.COMPLETED, "clean-day", null, Map.of())));
        assertThatThrownBy(() -> service.advanceBankDay(RUN)).isInstanceOf(ReconBankDayUnavailableException.class);

        when(runs.findRun(RUN)).thenReturn(Optional.of(run(RunStatus.COMPLETED, "clean-day", STATEMENT, Map.of())));
        assertThatThrownBy(() -> service.advanceBankDay(RUN)).isInstanceOf(ReconUnavailableException.class);

        when(bankSources.getIfAvailable()).thenReturn(bank);
        assertThatThrownBy(() -> service.advanceBankDay(RUN))
                .isInstanceOf(ReconBankDayUnavailableException.class)
                .hasMessageContaining("all 1 bank days of clean-day");
        when(runs.findRun(RUN))
                .thenReturn(Optional.of(run(
                        RunStatus.COMPLETED,
                        "holiday-in-transit",
                        STATEMENT,
                        Map.of(ReconRunService.BANK_DAYS_DELIVERED, 2L))));
        assertThatThrownBy(() -> service.advanceBankDay(RUN)).isInstanceOf(ReconBankDayUnavailableException.class);
        verify(bankIngest, never()).ingest(any(), any());
    }
}
