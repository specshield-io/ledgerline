package com.specshield.ledgerline.application;

import com.specshield.ledgerline.application.BankStatementStore.RawStatement;
import com.specshield.ledgerline.application.BreakStore.BreakEvent;
import com.specshield.ledgerline.application.BreakStore.BreakFilter;
import com.specshield.ledgerline.application.BreakStore.Proposal;
import com.specshield.ledgerline.application.BreakStore.StoredBreak;
import com.specshield.ledgerline.application.ReconRunStore.ReconRun;
import com.specshield.ledgerline.application.ReconRunStore.RunStatus;
import com.specshield.ledgerline.application.ReconRunStore.Signoff;
import com.specshield.ledgerline.application.SettlementStore.RawFile;
import com.specshield.ledgerline.domain.ledger.EntryType;
import com.specshield.ledgerline.domain.ledger.JournalEntry;
import com.specshield.ledgerline.domain.recon.BankFormat;
import com.specshield.ledgerline.domain.recon.BankStatementLine;
import com.specshield.ledgerline.domain.recon.BreakAging;
import com.specshield.ledgerline.domain.recon.BreakStatus;
import com.specshield.ledgerline.domain.recon.BusinessCalendar;
import com.specshield.ledgerline.domain.recon.LedgerItem;
import com.specshield.ledgerline.domain.recon.MatchCandidate;
import com.specshield.ledgerline.domain.recon.MatchResult;
import com.specshield.ledgerline.domain.recon.ReconScenario;
import com.specshield.ledgerline.domain.recon.ReconcilingItem;
import com.specshield.ledgerline.domain.recon.ResolutionCode;
import com.specshield.ledgerline.domain.recon.ResolutionPolicy;
import com.specshield.ledgerline.domain.recon.SettlementLine;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read side of reconciliation: runs, their breaks with age and SLA, and the files they reconciled. */
@Service
@Transactional(readOnly = true)
public class ReconQueryService {

    public static final int RECENT_RUNS = 20;

    /** A run with what the console shows about its files and bank days. */
    public record RunDetail(
            ReconRun run,
            String settlementFileName,
            String bankFileName,
            BankFormat bankFormat,
            LocalDate bankStatementAsOf,
            int bankDaysDelivered,
            Integer bankDaysTotal,
            List<ReconcilingItem> reconcilingItems,
            Signoff signoff) {}

    /** A break with its age in business days, aging bucket, SLA state and best candidate score. */
    public record BreakView(
            StoredBreak stored,
            int ageBusinessDays,
            String agingBucket,
            boolean slaBreached,
            Integer topCandidateScore) {}

    /**
     * A break with the three records it is about, where it has them, its history, its proposal, and the resolution
     * codes an operator may propose now (and which of them would need a second person's approval at its amount).
     */
    public record BreakDetail(
            BreakView view,
            JournalEntry entry,
            LedgerItem ledgerItem,
            SettlementLine settlementLine,
            BankStatementLine bankLine,
            List<BreakEvent> events,
            Proposal proposal,
            List<ResolutionCode> allowedResolutionCodes,
            List<ResolutionCode> requiresApprovalFor) {}

    /** A file as received, with the media type it is served as. */
    public record FileContent(String fileName, String mediaType, String content) {}

    private final ReconRunStore runs;
    private final BreakStore breaks;
    private final SettlementStore settlements;
    private final BankStatementStore statements;
    private final JournalStore journal;
    private final ReconScenarioService scenarios;
    private final BusinessCalendar calendar;
    private final ReconProperties properties;
    private final Clock clock;

    public ReconQueryService(
            ReconRunStore runs,
            BreakStore breaks,
            SettlementStore settlements,
            BankStatementStore statements,
            JournalStore journal,
            ReconScenarioService scenarios,
            BusinessCalendar calendar,
            ReconProperties properties,
            Clock clock) {
        this.runs = runs;
        this.breaks = breaks;
        this.settlements = settlements;
        this.statements = statements;
        this.journal = journal;
        this.scenarios = scenarios;
        this.calendar = calendar;
        this.properties = properties;
        this.clock = clock;
    }

    public List<ReconRun> recentRuns() {
        return runs.listRecent(RECENT_RUNS);
    }

    public RunDetail detail(UUID runId) {
        ReconRun run = run(runId);
        String settlementFileName = run.settlementFileId() == null
                ? null
                : settlements
                        .rawFile(run.settlementFileId())
                        .map(RawFile::fileName)
                        .orElse(null);
        RawStatement statement = run.bankStatementId() == null
                ? null
                : statements.rawStatement(run.bankStatementId()).orElse(null);
        LocalDate asOf = run.bankStatementId() == null
                ? null
                : statements
                        .findStatement(run.bankStatementId())
                        .map(BankStatementStore.StoredBankStatement::asOfDate)
                        .orElse(null);
        Integer total = run.scenario() == null
                ? null
                : scenarios
                        .dataset(ReconScenario.fromSlug(run.scenario()), run.processorAccountId())
                        .bankDays()
                        .size();
        return new RunDetail(
                run,
                settlementFileName,
                statement == null ? null : statement.fileName(),
                statement == null ? null : statement.format(),
                asOf,
                run.stats()
                        .getOrDefault(ReconRunService.BANK_DAYS_DELIVERED, 0L)
                        .intValue(),
                total,
                reconcilingItems(run),
                runs.findSignoff(runId).orElse(new Signoff(null, null, null, null, null)));
    }

    public List<BreakView> breaks(UUID runId, BreakFilter filter) {
        run(runId);
        Instant now = clock.instant();
        return breaks.findByRun(runId, filter).stream().map(b -> view(b, now)).toList();
    }

    public BreakDetail breakDetail(long breakId) {
        StoredBreak b = breaks.findById(breakId).orElseThrow(() -> new ReconBreakNotFoundException(breakId));
        JournalEntry entry = b.journalEntryId() == null
                ? null
                : journal.findById(b.journalEntryId()).orElse(null);
        LedgerItem item = entry == null
                ? null
                : LedgerItems.from(List.of(entry)).stream().findFirst().orElse(null);
        boolean proposable = b.status() == BreakStatus.OPEN || b.status() == BreakStatus.INVESTIGATING;
        List<ResolutionCode> allowed = proposable ? ResolutionPolicy.allowed(b.type()) : List.of();
        return new BreakDetail(
                view(b, clock.instant()),
                entry,
                item,
                b.settlementLineId() == null
                        ? null
                        : settlements.findLine(b.settlementLineId()).orElse(null),
                b.bankLineId() == null
                        ? null
                        : statements.findLine(b.bankLineId()).orElse(null),
                breaks.events(breakId),
                breaks.findProposal(breakId).orElse(null),
                allowed,
                allowed.stream()
                        .filter(code -> ResolutionPolicy.requiresApproval(
                                code, b.amountMinor(), properties.approvalThresholdMinor()))
                        .toList());
    }

    public FileContent settlementFile(UUID runId) {
        ReconRun run = run(runId);
        RawFile file = run.settlementFileId() == null
                ? null
                : settlements.rawFile(run.settlementFileId()).orElse(null);
        if (file == null) {
            throw new ReconFileNotFoundException("run " + runId + " has no settlement file yet");
        }
        return new FileContent(file.fileName(), "text/csv", file.content());
    }

    public FileContent bankFile(UUID runId) {
        ReconRun run = run(runId);
        RawStatement file = run.bankStatementId() == null
                ? null
                : statements.rawStatement(run.bankStatementId()).orElse(null);
        if (file == null) {
            throw new ReconFileNotFoundException("run " + runId + " has no bank statement yet");
        }
        return new FileContent(
                file.fileName(), file.format() == BankFormat.CSV ? "text/csv" : "text/plain", file.content());
    }

    private ReconRun run(UUID runId) {
        return runs.findRun(runId).orElseThrow(() -> new ReconRunNotFoundException(runId));
    }

    private BreakView view(StoredBreak b, Instant now) {
        Instant end = b.status().isOpen() || b.resolvedAt() == null ? now : b.resolvedAt();
        int age = BreakAging.ageBusinessDays(b.openedAt(), end, calendar);
        Integer top = b.candidates().stream()
                .map(MatchCandidate::score)
                .max(Comparator.naturalOrder())
                .orElse(null);
        return new BreakView(
                b,
                age,
                BreakAging.bucket(age),
                BreakAging.slaBreached(b.status(), b.slaDueAt(), b.resolvedAt(), now),
                top);
    }

    /**
     * The run's known timing differences, which are not breaks: payouts still in transit, and captures or refunds
     * booked after MockPay's cutoff that are unsettled (matched to a line without a payout, or not in the file) and
     * have no break. The same items the matcher reports. Empty until the run completes.
     */
    List<ReconcilingItem> reconcilingItems(ReconRun run) {
        if (run.status() != RunStatus.COMPLETED) {
            return List.of();
        }
        List<StoredBreak> runBreaks = breaks.findByRun(run.id(), BreakFilter.ANY);
        List<ReconcilingItem> items = new ArrayList<>();
        for (StoredBreak b : runBreaks) {
            if (b.status() == BreakStatus.IN_TRANSIT) {
                items.add(new ReconcilingItem(
                        ReconcilingItem.IN_TRANSIT,
                        b.payoutId(),
                        b.expectedMinor() == null ? 0 : b.expectedMinor(),
                        b.expectedBy()));
            }
        }
        // Settled matches and breaks cover an entry; an R1 match to an unsettled line (no payout) does not.
        Set<UUID> covered = Stream.concat(
                        runs.findMatches(run.id()).stream()
                                .filter(m -> m.payoutId() != null)
                                .map(MatchResult::journalEntryId),
                        runBreaks.stream().map(StoredBreak::journalEntryId))
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Instant cutoff = run.businessDate()
                .minusDays(1)
                .atTime(properties.processorCutoffUtc())
                .toInstant(ZoneOffset.UTC);
        for (LedgerItem item : LedgerItems.from(journal.findByProcessorAccount(run.processorAccountId()))) {
            boolean capturesOrRefunds = item.type() == EntryType.CAPTURE || item.type() == EntryType.REFUND;
            if (capturesOrRefunds && !item.effectiveAt().isBefore(cutoff) && !covered.contains(item.entryId())) {
                items.add(new ReconcilingItem(
                        ReconcilingItem.CAPTURED_AFTER_CUTOFF,
                        item.paymentId() != null
                                ? item.paymentId()
                                : item.entryId().toString(),
                        item.netMinor(),
                        calendar.nextBusinessDay(run.businessDate())));
            }
        }
        items.sort(Comparator.comparing(ReconcilingItem::kind).thenComparing(ReconcilingItem::ref));
        return items;
    }
}
