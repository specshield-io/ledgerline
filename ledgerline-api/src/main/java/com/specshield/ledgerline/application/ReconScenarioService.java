package com.specshield.ledgerline.application;

import com.specshield.ledgerline.application.BankStatementSource.BankStatementRequest;
import com.specshield.ledgerline.application.BankStatementSource.GeneratedBankStatement;
import com.specshield.ledgerline.application.BankStatementStore.RawStatement;
import com.specshield.ledgerline.application.ProcessorSettlementSource.GeneratedSettlement;
import com.specshield.ledgerline.application.ProcessorSettlementSource.SettlementRequest;
import com.specshield.ledgerline.application.ReconRunStore.ReconRun;
import com.specshield.ledgerline.application.ReconRunStore.RunStatus;
import com.specshield.ledgerline.domain.recon.BankDay;
import com.specshield.ledgerline.domain.recon.BankFormat;
import com.specshield.ledgerline.domain.recon.BusinessCalendar;
import com.specshield.ledgerline.domain.recon.ReconScenario;
import com.specshield.ledgerline.domain.recon.ScenarioDataset;
import com.specshield.ledgerline.domain.recon.ScenarioDatasets;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.random.RandomGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Starts the deterministic reconciliation scenarios (ADR 0007, D12) and delivers their later bank days. A scenario
 * run gets a fresh processor account {@code mp_acct_<8 hex>}; its dataset is seeded, its files generated and ingested,
 * and the run executed on a virtual thread after the RUNNING run is committed, as chaos scenarios do. Without the
 * gated generators ({@code ledgerline.recon.enabled}) nothing starts.
 */
@Service
public class ReconScenarioService {

    private static final Logger log = LoggerFactory.getLogger(ReconScenarioService.class);

    /** What a start returns at once. */
    public record RunAccepted(UUID runId, String scenario, String processorAccountId, RunStatus status) {}

    /** What delivering a bank day did. */
    public record BankDayDelivered(UUID runId, int bankDaysDelivered, IngestResult.Outcome outcome, UUID statementId) {}

    private final ObjectProvider<ProcessorSettlementSource> settlementSources;
    private final ObjectProvider<BankStatementSource> bankSources;
    private final ReconDatasetSeeder seeder;
    private final SettlementIngestService settlementIngest;
    private final BankStatementIngestService bankIngest;
    private final ReconRunService recon;
    private final ReconRunStore runs;
    private final BankStatementStore statements;
    private final LedgerService ledger;
    private final BusinessCalendar calendar;
    private final ReconProperties properties;
    private final RandomGenerator random;
    private final ExecutorService executor;

    @Autowired
    public ReconScenarioService(
            ObjectProvider<ProcessorSettlementSource> settlementSources,
            ObjectProvider<BankStatementSource> bankSources,
            ReconDatasetSeeder seeder,
            SettlementIngestService settlementIngest,
            BankStatementIngestService bankIngest,
            ReconRunService recon,
            ReconRunStore runs,
            BankStatementStore statements,
            LedgerService ledger,
            BusinessCalendar calendar,
            ReconProperties properties) {
        this(
                settlementSources,
                bankSources,
                seeder,
                settlementIngest,
                bankIngest,
                recon,
                runs,
                statements,
                ledger,
                calendar,
                properties,
                new SecureRandom(),
                Executors.newVirtualThreadPerTaskExecutor());
    }

    ReconScenarioService(
            ObjectProvider<ProcessorSettlementSource> settlementSources,
            ObjectProvider<BankStatementSource> bankSources,
            ReconDatasetSeeder seeder,
            SettlementIngestService settlementIngest,
            BankStatementIngestService bankIngest,
            ReconRunService recon,
            ReconRunStore runs,
            BankStatementStore statements,
            LedgerService ledger,
            BusinessCalendar calendar,
            ReconProperties properties,
            RandomGenerator random,
            ExecutorService executor) {
        this.settlementSources = settlementSources;
        this.bankSources = bankSources;
        this.seeder = seeder;
        this.settlementIngest = settlementIngest;
        this.bankIngest = bankIngest;
        this.recon = recon;
        this.runs = runs;
        this.statements = statements;
        this.ledger = ledger;
        this.calendar = calendar;
        this.properties = properties;
        this.random = random;
        this.executor = executor;
    }

    /** The dataset of a scenario for an account, rebuilt the same way every time. */
    public ScenarioDataset dataset(ReconScenario scenario, String processorAccountId) {
        return ScenarioDatasets.build(
                scenario,
                processorAccountId,
                properties.demoBusinessDate(),
                ledger.feeSchedule(),
                properties.disputeFeeMinor(),
                properties.openingBalanceMinor(),
                properties.bankAccountRef(),
                calendar);
    }

    /**
     * Records a RUNNING run for a fresh account and prepares and executes it in the background.
     *
     * @param bankFormat the statement format, or null for {@code ledgerline.recon.bank-format}
     * @param actor the run's trigger and audit actor, {@code recon:<slug>} for the public API
     * @throws com.specshield.ledgerline.domain.recon.UnknownReconScenarioException for an unknown slug
     * @throws ReconUnavailableException when the generators are off
     */
    public RunAccepted start(String slug, BankFormat bankFormat, String actor) {
        ReconScenario scenario = ReconScenario.fromSlug(slug);
        ProcessorSettlementSource settlement = settlementSources.getIfAvailable();
        BankStatementSource bank = bankSources.getIfAvailable();
        if (settlement == null || bank == null) {
            throw new ReconUnavailableException(
                    "Reconciliation scenarios need the synthetic MockPay and bank generators, which are off in this"
                            + " deployment.");
        }
        BankFormat format = bankFormat == null ? properties.bankFormat() : bankFormat;
        String account = "mp_acct_" + HexFormat.of().toHexDigits(random.nextInt());
        UUID runId = recon.createRun(account, properties.demoBusinessDate(), slug, actor);
        executor.submit(() -> prepareAndExecute(runId, scenario, account, format, settlement, bank));
        return new RunAccepted(runId, slug, account, RunStatus.RUNNING);
    }

    void prepareAndExecute(
            UUID runId,
            ReconScenario scenario,
            String account,
            BankFormat format,
            ProcessorSettlementSource settlement,
            BankStatementSource bank) {
        UUID fileId;
        UUID statementId;
        try {
            ScenarioDataset dataset = dataset(scenario, account);
            seeder.seed(dataset, scenario.slug());
            GeneratedSettlement files = settlement.generate(new SettlementRequest(
                    account,
                    dataset.businessDate(),
                    dataset.processorStartingBalanceMinor(),
                    dataset.activity(),
                    dataset.payouts(),
                    dataset.duplicateBalanceTransactionIds()));
            fileId = settlementIngest
                    .ingest(account, dataset.businessDate(), files)
                    .id();
            statementId = bankIngest
                    .ingest(account, generate(bank, dataset, 0, format))
                    .id();
            recon.recordBankDaysDelivered(runId, 1);
        } catch (RuntimeException e) {
            log.warn("recon scenario {} run {} failed before matching: {}", scenario.slug(), runId, e.getMessage());
            recon.markFailed(runId, e);
            return;
        }
        try {
            recon.execute(runId, fileId, statementId);
        } catch (RuntimeException e) {
            log.warn("recon scenario {} run {} failed: {}", scenario.slug(), runId, e.getMessage());
        }
    }

    /**
     * Delivers the scenario's next bank day to a completed run: generated with the previous closing as its opening,
     * or the previous file's bytes again for a resend. A file that is not a duplicate is reconciled with
     * {@link ReconRunService#rerunBankLayer}.
     *
     * @throws ReconRunNotFoundException for an unknown run
     * @throws ReconRunInProgressException while the run is RUNNING
     * @throws ReconBankDayUnavailableException when the run has no further bank day
     * @throws ReconUnavailableException when the bank generator is off
     */
    public BankDayDelivered advanceBankDay(UUID runId) {
        ReconRun run = runs.findRun(runId).orElseThrow(() -> new ReconRunNotFoundException(runId));
        if (run.status() == RunStatus.RUNNING) {
            throw new ReconRunInProgressException(run.processorAccountId());
        }
        if (run.status() != RunStatus.COMPLETED || run.scenario() == null || run.bankStatementId() == null) {
            throw new ReconBankDayUnavailableException(
                    "run " + runId + " is " + run.status() + " and has no scenario bank days to deliver");
        }
        BankStatementSource bank = bankSources.getIfAvailable();
        if (bank == null) {
            throw new ReconUnavailableException("The synthetic bank generator is off in this deployment.");
        }
        ScenarioDataset dataset = dataset(ReconScenario.fromSlug(run.scenario()), run.processorAccountId());
        int delivered = run.stats()
                .getOrDefault(ReconRunService.BANK_DAYS_DELIVERED, 1L)
                .intValue();
        if (delivered >= dataset.bankDays().size()) {
            throw new ReconBankDayUnavailableException("run " + runId + " has received all "
                    + dataset.bankDays().size() + " bank days of " + run.scenario());
        }
        RawStatement previous = statements.rawStatement(run.bankStatementId()).orElseThrow();
        BankDay day = dataset.bankDays().get(delivered);
        GeneratedBankStatement file = day.byteIdenticalResendOfPrevious()
                ? new GeneratedBankStatement(previous.fileName(), previous.format(), previous.content())
                : generate(bank, dataset, delivered, previous.format());
        IngestResult result = bankIngest.ingest(run.processorAccountId(), file);
        recon.recordBankDaysDelivered(runId, delivered + 1);
        if (result.outcome() != IngestResult.Outcome.DUPLICATE) {
            recon.rerunBankLayer(runId, result.id());
        }
        return new BankDayDelivered(runId, delivered + 1, result.outcome(), result.id());
    }

    private GeneratedBankStatement generate(
            BankStatementSource bank, ScenarioDataset dataset, int index, BankFormat format) {
        BankDay day = dataset.bankDays().get(index);
        return bank.generate(new BankStatementRequest(
                dataset.processorAccountId(),
                properties.bankAccountRef(),
                day.asOf(),
                format,
                ScenarioDatasets.openingOf(dataset, index, properties.openingBalanceMinor()),
                day.groupStatus(),
                day.lines()));
    }
}
