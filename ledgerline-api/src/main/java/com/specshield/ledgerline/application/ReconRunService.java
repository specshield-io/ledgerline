package com.specshield.ledgerline.application;

import com.specshield.ledgerline.application.BankStatementStore.StoredBankStatement;
import com.specshield.ledgerline.application.BreakStore.BreakFilter;
import com.specshield.ledgerline.application.BreakStore.NewBreak;
import com.specshield.ledgerline.application.BreakStore.StoredBreak;
import com.specshield.ledgerline.application.ReconRunStore.ReconRun;
import com.specshield.ledgerline.application.ReconRunStore.RunStatus;
import com.specshield.ledgerline.application.SettlementStore.StoredSettlementFile;
import com.specshield.ledgerline.domain.Money;
import com.specshield.ledgerline.domain.OrderIds;
import com.specshield.ledgerline.domain.ledger.EntrySource;
import com.specshield.ledgerline.domain.ledger.EntryType;
import com.specshield.ledgerline.domain.ledger.InvariantCode;
import com.specshield.ledgerline.domain.ledger.InvariantResult;
import com.specshield.ledgerline.domain.ledger.InvariantStatus;
import com.specshield.ledgerline.domain.ledger.JournalEntry;
import com.specshield.ledgerline.domain.ledger.PostingRules;
import com.specshield.ledgerline.domain.recon.BankStatementLine;
import com.specshield.ledgerline.domain.recon.BreakDraft;
import com.specshield.ledgerline.domain.recon.BreakLayer;
import com.specshield.ledgerline.domain.recon.BreakStatus;
import com.specshield.ledgerline.domain.recon.BreakType;
import com.specshield.ledgerline.domain.recon.BusinessCalendar;
import com.specshield.ledgerline.domain.recon.LedgerItem;
import com.specshield.ledgerline.domain.recon.MatchResult;
import com.specshield.ledgerline.domain.recon.MatchRule;
import com.specshield.ledgerline.domain.recon.PostingRequest;
import com.specshield.ledgerline.domain.recon.ReconInput;
import com.specshield.ledgerline.domain.recon.ReconMatcher;
import com.specshield.ledgerline.domain.recon.ReconOutcome;
import com.specshield.ledgerline.domain.recon.ReconPolicy;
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
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import net.javacrumbs.shedlock.core.ClockProvider;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs three-way reconciliation for one processor account and business date (ADR 0007, D8 to D13): the pure
 * {@link ReconMatcher} over the stored files and the journal, its matches, postings and breaks, then the L3 balance
 * proof. Runs of one account are serialised by the ShedLock lock {@code recon-run-<account>}; a run that finds it taken
 * is rejected with {@link ReconRunInProgressException}. Lock times use ShedLock's own clock, as in {@code DemoReset}.
 */
@Service
public class ReconRunService {

    static final String ACTOR = "recon";
    static final String LOCK_PREFIX = "recon-run-";
    static final Duration LOCK_AT_MOST = Duration.ofMinutes(2);
    static final int FAILURE_DETAIL_MAX = 500;
    static final String SOURCE_BANK_LINE = "BANK_LINE";
    static final String RUN_STARTED = "RECON_RUN_STARTED";
    static final String RUN_COMPLETED = "RECON_RUN_COMPLETED";
    static final String RUN_FAILED = "RECON_RUN_FAILED";
    static final String BREAK_AUTO_CLEARED = "RECON_BREAK_AUTO_CLEARED";

    /** Matches that tie a payout to the bank; their payouts and bank lines are done for the rest of the run. */
    static final Set<MatchRule> BANK_RULES = EnumSet.of(MatchRule.R2, MatchRule.R4, MatchRule.MANUAL);

    private final ReconRunStore runs;
    private final BreakStore breaks;
    private final SettlementStore settlements;
    private final BankStatementStore statements;
    private final JournalStore journal;
    private final LedgerService ledger;
    private final LedgerInvariantService invariants;
    private final LockingTaskExecutor locks;
    private final TransactionTemplate tx;
    private final ReconAudit audit;
    private final BusinessCalendar calendar;
    private final ReconProperties properties;
    private final OrderIds ids;
    private final Clock clock;

    public ReconRunService(
            ReconRunStore runs,
            BreakStore breaks,
            SettlementStore settlements,
            BankStatementStore statements,
            JournalStore journal,
            LedgerService ledger,
            LedgerInvariantService invariants,
            LockingTaskExecutor locks,
            PlatformTransactionManager transactions,
            ReconAudit audit,
            BusinessCalendar calendar,
            ReconProperties properties,
            OrderIds ids,
            Clock clock) {
        this.runs = runs;
        this.breaks = breaks;
        this.settlements = settlements;
        this.statements = statements;
        this.journal = journal;
        this.ledger = ledger;
        this.invariants = invariants;
        this.locks = locks;
        this.tx = new TransactionTemplate(transactions);
        this.audit = audit;
        this.calendar = calendar;
        this.properties = properties;
        this.ids = ids;
        this.clock = clock;
    }

    /**
     * Records a RUNNING run.
     *
     * @param triggeredBy the audit actor: {@code recon}, {@code recon:<slug>} or {@code operator:<username>}
     */
    @Transactional
    public UUID createRun(String processorAccountId, LocalDate businessDate, String scenario, String triggeredBy) {
        if (!triggeredBy.equals(ACTOR)
                && !triggeredBy.startsWith(ACTOR + ":")
                && !triggeredBy.startsWith("operator:")) {
            throw new IllegalArgumentException("triggeredBy must be recon, recon:<slug> or operator:<username>");
        }
        UUID id = ids.next();
        Instant now = clock.instant();
        runs.createRun(new ReconRun(
                id,
                scenario,
                processorAccountId,
                businessDate,
                RunStatus.RUNNING,
                now,
                null,
                triggeredBy,
                null,
                null,
                Map.of(),
                null));
        Map<String, Object> detail = runDetail(id, processorAccountId);
        detail.put("businessDate", businessDate.toString());
        if (scenario != null) {
            detail.put("scenario", scenario);
        }
        audit.append(RUN_STARTED, triggeredBy, detail);
        return id;
    }

    /**
     * Reconciles the run's files against the journal in one transaction, under the account's lock. On any failure the
     * transaction rolls back, the run is marked FAILED (detail at most 500 characters) and the exception is rethrown.
     *
     * @param settlementFileId the MockPay file, or null; without it L1 has no lines
     * @param bankStatementId the bank statement, or null; without it L2 is skipped
     * @throws ReconRunInProgressException if another run of the account holds the lock (this run is then FAILED)
     */
    public void execute(UUID runId, UUID settlementFileId, UUID bankStatementId) {
        ReconRun run = runs.findRun(runId).orElseThrow(() -> new ReconRunNotFoundException(runId));
        if (run.status() != RunStatus.RUNNING) {
            throw new IllegalStateException("run " + runId + " is " + run.status() + ", not RUNNING");
        }
        try {
            locked(run.processorAccountId(), () -> {
                tx.executeWithoutResult(status -> reconcile(run, settlementFileId, bankStatementId));
                return null;
            });
        } catch (RuntimeException e) {
            fail(run, e);
            throw e;
        }
    }

    /**
     * Re-runs the bank passes (R2, R4, leftovers) and L3 of a completed run against a later statement, under the
     * account's lock. Payouts and bank lines matched before stay matched; an in-transit payout that now matches is
     * AUTO_CLEARED as MATCHED_LATE, one past its window becomes PAYOUT_OVERDUE, and an L3 break whose invariant ties
     * again is AUTO_CLEARED. A failure rolls back and leaves the run as it was.
     *
     * @throws ReconRunInProgressException if another run of the account holds the lock
     */
    public void rerunBankLayer(UUID runId, UUID newStatementId) {
        ReconRun run = runs.findRun(runId).orElseThrow(() -> new ReconRunNotFoundException(runId));
        if (run.status() != RunStatus.COMPLETED) {
            throw new IllegalStateException("run " + runId + " is " + run.status() + ", not COMPLETED");
        }
        locked(run.processorAccountId(), () -> {
            tx.executeWithoutResult(status -> rerun(run, newStatementId));
            return null;
        });
    }

    // ---- the work, inside the lock and the transaction -------------------------------------------------------

    private void reconcile(ReconRun run, UUID settlementFileId, UUID bankStatementId) {
        String account = run.processorAccountId();
        Optional<StoredSettlementFile> file = settlementFile(account, settlementFileId);
        Optional<StoredBankStatement> statement = statement(account, bankStatementId);
        List<SettlementLine> lines = settlementFileId == null ? List.of() : settlements.linesForFile(settlementFileId);
        List<SettlementPayout> payouts = payoutsIn(account, lines);
        List<BankStatementLine> bankLines = bankStatementId == null ? List.of() : statements.lines(bankStatementId);
        List<LedgerItem> items = LedgerItems.from(journal.findByProcessorAccount(account));

        ReconOutcome outcome = ReconMatcher.match(new ReconInput(
                account,
                run.businessDate(),
                statement.map(StoredBankStatement::asOfDate).orElse(null),
                items,
                lines,
                payouts,
                bankLines,
                Set.of(),
                Set.of(),
                calendar,
                policy()));

        Instant now = clock.instant();
        runs.insertMatches(run.id(), outcome.matches(), ACTOR, now);
        post(account, outcome.postings());
        breaks.insertBreaks(run.id(), toNew(outcome.breaks(), now), ACTOR, now);

        List<InvariantResult> results = invariants.evaluate(account);
        breaks.insertBreaks(
                run.id(), toNew(ReconL3.breaksFor(results, properties.sev1ThresholdMinor()), now), ACTOR, now);

        Map<String, Long> stats = stats(run.id(), items, lines, payouts, bankLines, results, file, statement);
        runs.complete(run.id(), stats, settlementFileId, bankStatementId, now);
        completed(run, stats, false);
    }

    private void rerun(ReconRun run, UUID newStatementId) {
        String account = run.processorAccountId();
        StoredBankStatement statement = statement(account, newStatementId).orElseThrow();
        Optional<StoredSettlementFile> file = settlementFile(account, run.settlementFileId());
        List<SettlementLine> lines =
                run.settlementFileId() == null ? List.of() : settlements.linesForFile(run.settlementFileId());
        List<SettlementPayout> payouts = payoutsIn(account, lines);
        List<BankStatementLine> bankLines = statements.lines(newStatementId);
        List<LedgerItem> items = LedgerItems.from(journal.findByProcessorAccount(account));
        List<MatchResult> before = runs.findMatches(run.id());
        Set<Long> consumed = before.stream()
                .map(MatchResult::bankLineId)
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(HashSet::new));
        consumed.addAll(repeatedLines(run.bankStatementId(), bankLines));

        ReconOutcome outcome = ReconMatcher.matchBankLayer(new ReconInput(
                account,
                run.businessDate(),
                statement.asOfDate(),
                items,
                lines,
                payouts,
                bankLines,
                bankMatchedPayouts(before),
                consumed,
                calendar,
                policy()));

        Instant now = clock.instant();
        runs.insertMatches(run.id(), outcome.matches(), ACTOR, now);
        post(account, outcome.postings());

        Set<String> nowMatched = bankMatchedPayouts(outcome.matches());
        for (String payoutId : nowMatched) {
            for (StoredBreak b : breaks.findOpenL2ByPayout(payoutId)) {
                if (b.type() == BreakType.PAYOUT_IN_TRANSIT || b.type() == BreakType.PAYOUT_OVERDUE) {
                    autoClear(
                            run,
                            b,
                            ResolutionCode.MATCHED_LATE,
                            "matched on the statement of " + statement.asOfDate(),
                            now);
                }
            }
        }
        for (StoredBreak b : breaks.findByRun(
                run.id(), new BreakFilter(BreakStatus.IN_TRANSIT, BreakType.PAYOUT_IN_TRANSIT, null))) {
            if (!nowMatched.contains(b.payoutId())
                    && b.expectedBy() != null
                    && b.expectedBy().isBefore(statement.asOfDate())) {
                breaks.escalateToOverdue(
                        b.id(),
                        ReconL3.slaDueAt(
                                BreakType.PAYOUT_OVERDUE, null, LocalDate.ofInstant(now, ZoneOffset.UTC), calendar),
                        ACTOR,
                        "not at the bank by " + b.expectedBy() + "; statement of " + statement.asOfDate(),
                        now);
            }
        }
        List<BreakDraft> fresh = new ArrayList<>();
        for (BreakDraft d : outcome.breaks()) {
            if (d.payoutId() == null || breaks.findOpenL2ByPayout(d.payoutId()).isEmpty()) {
                fresh.add(d);
            }
        }
        breaks.insertBreaks(run.id(), toNew(fresh, now), ACTOR, now);

        List<InvariantResult> results = invariants.evaluate(account);
        settleL3(run, results, "on the statement of " + statement.asOfDate(), now);

        Map<String, Long> stats =
                stats(run.id(), items, lines, payouts, bankLines, results, file, Optional.of(statement));
        runs.complete(run.id(), stats, run.settlementFileId(), newStatementId, now);
        completed(run, stats, true);
    }

    /**
     * Re-proves a completed run's L3 after its breaks changed (an operator resolution and its posting), in the
     * caller's transaction: L3 breaks whose invariant ties again are AUTO_CLEARED, new failures open a break, and the
     * stats are recomputed. The run's status and files are unchanged.
     */
    @Transactional
    public void refreshL3(UUID runId) {
        ReconRun run = runs.findRun(runId).orElseThrow(() -> new ReconRunNotFoundException(runId));
        String account = run.processorAccountId();
        Instant now = clock.instant();
        List<InvariantResult> results = invariants.evaluate(account);
        settleL3(run, results, "after a break resolution", now);
        List<SettlementLine> lines =
                run.settlementFileId() == null ? List.of() : settlements.linesForFile(run.settlementFileId());
        List<BankStatementLine> bankLines =
                run.bankStatementId() == null ? List.of() : statements.lines(run.bankStatementId());
        runs.mergeStats(
                runId,
                stats(
                        runId,
                        LedgerItems.from(journal.findByProcessorAccount(account)),
                        lines,
                        payoutsIn(account, lines),
                        bankLines,
                        results,
                        settlementFile(account, run.settlementFileId()),
                        statement(account, run.bankStatementId())));
    }

    /** L3 breaks whose invariant passes now are AUTO_CLEARED; a failure without an open L3 break opens one. */
    private void settleL3(ReconRun run, List<InvariantResult> results, String context, Instant now) {
        Map<InvariantCode, InvariantStatus> statusByCode =
                results.stream().collect(Collectors.toMap(InvariantResult::code, InvariantResult::status));
        Set<String> stillOpen = new HashSet<>();
        for (StoredBreak b : breaks.findByRun(run.id(), new BreakFilter(null, null, BreakLayer.L3))) {
            if (!b.status().isOpen()) {
                continue;
            }
            Optional<InvariantCode> code = ReconL3.invariantOf(b.suggestedAction());
            if (code.isPresent() && statusByCode.get(code.get()) == InvariantStatus.PASS) {
                autoClear(run, b, null, code.get().id() + " ties " + context, now);
            } else {
                stillOpen.add(b.suggestedAction());
            }
        }
        List<BreakDraft> l3 = ReconL3.breaksFor(results, properties.sev1ThresholdMinor()).stream()
                .filter(d -> !stillOpen.contains(d.suggestedAction()))
                .toList();
        breaks.insertBreaks(run.id(), toNew(l3, now), ACTOR, now);
    }

    /** How many of a scenario's bank days the run has received, kept in its stats. */
    public static final String BANK_DAYS_DELIVERED = "bankDaysDelivered";

    @Transactional
    public void recordBankDaysDelivered(UUID runId, int delivered) {
        runs.mergeStats(runId, Map.of(BANK_DAYS_DELIVERED, (long) delivered));
    }

    /**
     * Records a run as FAILED when its preparation (seeding, generating or ingesting files) fails before
     * {@link #execute} could; the detail is at most 500 characters.
     */
    public void markFailed(UUID runId, RuntimeException cause) {
        fail(runs.findRun(runId).orElseThrow(() -> new ReconRunNotFoundException(runId)), cause);
    }

    // ---- helpers ----------------------------------------------------------------------------------------------

    /**
     * Lines of the new statement that repeat a line of the run's previous statement (same bank reference, type code,
     * amount and value date). A corrected or resent statement reports the same transactions again; they were
     * reconciled with the previous statement and are not matched or broken a second time.
     */
    private Set<Long> repeatedLines(UUID previousStatementId, List<BankStatementLine> lines) {
        if (previousStatementId == null) {
            return Set.of();
        }
        Set<String> seen = statements.lines(previousStatementId).stream()
                .map(ReconRunService::lineKey)
                .collect(Collectors.toSet());
        return lines.stream()
                .filter(l -> seen.contains(lineKey(l)))
                .map(BankStatementLine::id)
                .collect(Collectors.toSet());
    }

    static String lineKey(BankStatementLine line) {
        return line.bankRef() + "|" + line.typeCode() + "|" + line.amountMinor() + "|" + line.valueDate();
    }

    private <T> T locked(String processorAccountId, Supplier<T> work) {
        LockConfiguration lock = new LockConfiguration(
                ClockProvider.now(), LOCK_PREFIX + processorAccountId, LOCK_AT_MOST, Duration.ZERO);
        LockingTaskExecutor.TaskResult<T> result;
        try {
            result = locks.executeWithLock(work::get, lock);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException("reconciliation run failed", e);
        }
        if (!result.wasExecuted()) {
            throw new ReconRunInProgressException(processorAccountId);
        }
        return result.getResult();
    }

    private void fail(ReconRun run, RuntimeException cause) {
        String message = cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
        String detail = message.length() > FAILURE_DETAIL_MAX ? message.substring(0, FAILURE_DETAIL_MAX) : message;
        tx.executeWithoutResult(status -> {
            runs.fail(run.id(), detail, clock.instant());
            Map<String, Object> audited = runDetail(run.id(), run.processorAccountId());
            audited.put("failureDetail", detail);
            audit.append(RUN_FAILED, ACTOR, audited);
        });
    }

    private void completed(ReconRun run, Map<String, Long> stats, boolean bankRerun) {
        Map<String, Object> detail = runDetail(run.id(), run.processorAccountId());
        detail.put("bankRerun", bankRerun);
        detail.put("openBreaks", stats.get("openBreaks"));
        detail.put("autoMatchRateCountBps", stats.get("autoMatchRateCountBps"));
        audit.append(RUN_COMPLETED, ACTOR, detail);
    }

    private void autoClear(ReconRun run, StoredBreak b, ResolutionCode code, String note, Instant now) {
        breaks.autoClear(b.id(), code, ACTOR, note, now);
        Map<String, Object> detail = runDetail(run.id(), run.processorAccountId());
        detail.put("breakId", b.id());
        detail.put("breakType", b.type().name());
        if (code != null) {
            detail.put("resolutionCode", code.name());
        }
        audit.append(BREAK_AUTO_CLEARED, ACTOR, detail);
    }

    private static Map<String, Object> runDetail(UUID runId, String processorAccountId) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("runId", runId.toString());
        detail.put("processorAccountId", processorAccountId);
        return detail;
    }

    private ReconPolicy policy() {
        return new ReconPolicy(
                properties.arrivalWindowBusinessDays(),
                properties.sev1ThresholdMinor(),
                properties.processorCutoffUtc());
    }

    private Optional<StoredSettlementFile> settlementFile(String account, UUID fileId) {
        if (fileId == null) {
            return Optional.empty();
        }
        StoredSettlementFile file = settlements
                .findFile(fileId)
                .orElseThrow(() -> new IllegalArgumentException("settlement file " + fileId + " not found"));
        if (!file.processorAccountId().equals(account)) {
            throw new IllegalArgumentException(
                    "settlement file " + fileId + " belongs to " + file.processorAccountId());
        }
        return Optional.of(file);
    }

    private Optional<StoredBankStatement> statement(String account, UUID statementId) {
        if (statementId == null) {
            return Optional.empty();
        }
        StoredBankStatement statement = statements
                .findStatement(statementId)
                .orElseThrow(() -> new IllegalArgumentException("bank statement " + statementId + " not found"));
        if (!statement.processorAccountId().equals(account)) {
            throw new IllegalArgumentException(
                    "bank statement " + statementId + " belongs to " + statement.processorAccountId());
        }
        return Optional.of(statement);
    }

    /** The account's payouts that have a payout row in these lines. */
    private List<SettlementPayout> payoutsIn(String account, List<SettlementLine> lines) {
        Set<String> inFile = lines.stream()
                .filter(l -> l.category() == ReportingCategory.PAYOUT && l.payoutId() != null)
                .map(SettlementLine::payoutId)
                .collect(Collectors.toSet());
        return settlements.payoutsForAccount(account).stream()
                .filter(p -> inFile.contains(p.payoutId()))
                .toList();
    }

    private static Set<String> bankMatchedPayouts(List<MatchResult> matches) {
        return matches.stream()
                .filter(m -> BANK_RULES.contains(m.rule()) && m.payoutId() != null)
                .map(MatchResult::payoutId)
                .collect(Collectors.toSet());
    }

    /** BANK_DEPOSIT and UNIDENTIFIED_RECEIPT entries, idempotent on the bank line (source BANK_LINE). */
    private void post(String account, List<PostingRequest> postings) {
        for (PostingRequest p : postings) {
            EntrySource source = new EntrySource(
                    ledger.newEntryId(),
                    SOURCE_BANK_LINE,
                    String.valueOf(p.bankLineId()),
                    account,
                    p.valueDate().atStartOfDay(ZoneOffset.UTC).toInstant());
            JournalEntry entry = p.type() == EntryType.BANK_DEPOSIT
                    ? PostingRules.bankDeposit(source, p.payoutId(), Money.usd(p.amountMinor()))
                    : PostingRules.unidentifiedReceipt(source, Money.usd(p.amountMinor()));
            ledger.post(entry, ACTOR);
        }
    }

    private List<NewBreak> toNew(List<BreakDraft> drafts, Instant now) {
        LocalDate today = LocalDate.ofInstant(now, ZoneOffset.UTC);
        return drafts.stream()
                .map(d -> new NewBreak(d, ReconL3.slaDueAt(d.type(), d.expectedBy(), today, calendar)))
                .toList();
    }

    private Map<String, Long> stats(
            UUID runId,
            List<LedgerItem> items,
            List<SettlementLine> lines,
            List<SettlementPayout> payouts,
            List<BankStatementLine> bankLines,
            List<InvariantResult> results,
            Optional<StoredSettlementFile> file,
            Optional<StoredBankStatement> statement) {
        return ReconStats.compute(new ReconStats.Inputs(
                items.size(),
                lines,
                payouts,
                bankLines.size(),
                runs.findMatches(runId),
                breaks.findByRun(runId, BreakFilter.ANY),
                results,
                file.map(StoredSettlementFile::receivedAt).orElse(null),
                statement.map(StoredBankStatement::receivedAt).orElse(null)));
    }
}
