package com.specshield.ledgerline.application;

import com.specshield.ledgerline.application.BankStatementStore.StatementHeader;
import com.specshield.ledgerline.application.BreakStore.BreakFilter;
import com.specshield.ledgerline.application.BreakStore.Proposal;
import com.specshield.ledgerline.application.BreakStore.StoredBreak;
import com.specshield.ledgerline.application.ReconRunStore.ReconRun;
import com.specshield.ledgerline.application.ReconRunStore.RunStatus;
import com.specshield.ledgerline.application.ReconRunStore.Signoff;
import com.specshield.ledgerline.application.SettlementStore.FileHeader;
import com.specshield.ledgerline.domain.ledger.EntryType;
import com.specshield.ledgerline.domain.ledger.InvariantCode;
import com.specshield.ledgerline.domain.ledger.InvariantResult;
import com.specshield.ledgerline.domain.ledger.InvariantStatus;
import com.specshield.ledgerline.domain.ledger.JournalEntry;
import com.specshield.ledgerline.domain.recon.BreakAging;
import com.specshield.ledgerline.domain.recon.BreakLayer;
import com.specshield.ledgerline.domain.recon.BreakStatus;
import com.specshield.ledgerline.domain.recon.BreakType;
import com.specshield.ledgerline.domain.recon.BusinessCalendar;
import com.specshield.ledgerline.domain.recon.FourEyesViolationException;
import com.specshield.ledgerline.domain.recon.MatchResult;
import com.specshield.ledgerline.domain.recon.MatchRule;
import com.specshield.ledgerline.domain.recon.PayoutStatus;
import com.specshield.ledgerline.domain.recon.ReportCsv;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportAdjustment;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportAgingRow;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportBankFileRef;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportFileRef;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportHeader;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportItem;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportLayerResult;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportOpenBreak;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportProof;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportRollForward;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportSignOff;
import com.specshield.ledgerline.domain.recon.ReportMarkdown;
import com.specshield.ledgerline.domain.recon.ReportingCategory;
import com.specshield.ledgerline.domain.recon.SettlementLine;
import com.specshield.ledgerline.domain.recon.SettlementPayout;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The daily reconciliation report of a run (ADR 0007, D10) and its sign-off. The report is built live from the run,
 * its breaks, its matches and the ledger, until a reviewer signs it: the Markdown is then frozen with its SHA-256 and
 * served verbatim ever after.
 */
@Service
public class ReconReportService {

    public static final int TOP_BREAKS = 10;
    static final String PREPARED = "RECON_REPORT_PREPARED";
    static final String REVIEWED = "RECON_REPORT_REVIEWED";
    /** ADR 0007, D9, in the report's column order; the labels are BreakAging.bucket's. */
    static final List<String> AGING_BUCKETS = List.of("0-1", "2-3", "4-7", "8-30", ">30");

    static final Set<MatchRule> BANK_AUTO_RULES = EnumSet.of(MatchRule.R2, MatchRule.R4);

    /** The clearing accounts the three-way proof shows, the invariant that proves each, and its outside figure. */
    record ProofSpec(String accountCode, InvariantCode invariant, String externalLabel) {}

    static final List<ProofSpec> PROOFS = List.of(
            new ProofSpec("1100", InvariantCode.PROCESSOR_RECEIVABLE_TIES, "MockPay ending balance"),
            new ProofSpec("1010", InvariantCode.IN_TRANSIT_TIES, "PAID payouts not yet at the bank"),
            new ProofSpec("1000", InvariantCode.CASH_TIES_TO_BANK, "Bank closing ledger balance"));

    static final Set<InvariantCode> L3_INVARIANTS = EnumSet.of(
            InvariantCode.PROCESSOR_RECEIVABLE_TIES,
            InvariantCode.IN_TRANSIT_TIES,
            InvariantCode.CASH_TIES_TO_BANK,
            InvariantCode.SUSPENSE_NOT_AGED);

    private final ReconRunStore runs;
    private final BreakStore breaks;
    private final SettlementStore settlements;
    private final BankStatementStore statements;
    private final JournalStore journal;
    private final LedgerQueries ledger;
    private final LedgerInvariantService invariants;
    private final ReconQueryService queries;
    private final ReconAudit audit;
    private final BusinessCalendar calendar;
    private final ReconProperties properties;
    private final Clock clock;

    public ReconReportService(
            ReconRunStore runs,
            BreakStore breaks,
            SettlementStore settlements,
            BankStatementStore statements,
            JournalStore journal,
            LedgerQueries ledger,
            LedgerInvariantService invariants,
            ReconQueryService queries,
            ReconAudit audit,
            BusinessCalendar calendar,
            ReconProperties properties,
            Clock clock) {
        this.runs = runs;
        this.breaks = breaks;
        this.settlements = settlements;
        this.statements = statements;
        this.journal = journal;
        this.ledger = ledger;
        this.invariants = invariants;
        this.queries = queries;
        this.audit = audit;
        this.calendar = calendar;
        this.properties = properties;
        this.clock = clock;
    }

    // ---- the report ------------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public ReconReport build(UUID runId) {
        ReconRun run = run(runId);
        String account = run.processorAccountId();
        Instant now = clock.instant();
        Optional<FileHeader> file = Optional.ofNullable(run.settlementFileId()).flatMap(settlements::fileHeader);
        Optional<StatementHeader> statement =
                Optional.ofNullable(run.bankStatementId()).flatMap(statements::statementHeader);
        List<InvariantResult> results = invariants.evaluate(account);
        List<StoredBreak> runBreaks = breaks.findByRun(runId, BreakFilter.ANY);
        List<MatchResult> matches = runs.findMatches(runId);
        List<SettlementLine> lines =
                run.settlementFileId() == null ? List.of() : settlements.linesForFile(run.settlementFileId());

        ReportHeader header = new ReportHeader(
                runId,
                run.scenario(),
                account,
                run.businessDate(),
                run.status().name(),
                now,
                file.map(f -> new ReportFileRef(f.fileName(), f.sha256(), f.receivedAt()))
                        .orElse(null),
                statement
                        .map(s -> new ReportBankFileRef(
                                s.fileName(),
                                s.format(),
                                s.accountRef(),
                                s.asOfDate(),
                                s.asOfModifier(),
                                s.sha256(),
                                s.receivedAt()))
                        .orElse(null));
        ReportRollForward rollForward = file.map(f -> new ReportRollForward(
                        f.summary().startingMinor(),
                        f.summary().activityMinor(),
                        f.summary().payoutsMinor(),
                        f.summary().endingMinor(),
                        identityHolds(f)))
                .orElse(null);
        return new ReconReport(
                header,
                proofs(account, results, runBreaks),
                rollForward,
                matchResults(account, lines, matches, runBreaks, results),
                run.stats().getOrDefault("autoMatchRateCountBps", 0L),
                run.stats().getOrDefault("autoMatchRateValueBps", 0L),
                aging(runBreaks, now),
                items(run, runBreaks),
                topOpenBreaks(runBreaks, now),
                adjustments(runBreaks),
                results,
                signOff(runId));
    }

    /** The frozen text once reviewed; until then the report rendered now. */
    @Transactional(readOnly = true)
    public String markdown(UUID runId) {
        run(runId);
        return runs.reportMarkdown(runId)
                .orElseGet(() -> ReportMarkdown.render(build(runId).toDocument()));
    }

    /** One row per break of the run, by id. */
    @Transactional(readOnly = true)
    public String csv(UUID runId) {
        run(runId);
        Instant now = clock.instant();
        List<ReportCsv.Row> rows = new ArrayList<>();
        for (StoredBreak b : breaks.findByRun(runId, BreakFilter.ANY)) {
            Optional<Proposal> proposal = breaks.findProposal(b.id());
            int age = age(b, now);
            rows.add(new ReportCsv.Row(
                    b.id(),
                    b.layer(),
                    b.type(),
                    b.severity(),
                    b.status(),
                    b.ownerTeam(),
                    b.orderId(),
                    b.paymentId(),
                    b.payoutId(),
                    b.expectedMinor(),
                    b.actualMinor(),
                    b.amountMinor(),
                    b.openedAt(),
                    age,
                    BreakAging.bucket(age),
                    b.slaDueAt(),
                    b.resolutionCode(),
                    proposal.map(Proposal::proposedBy).orElse(null),
                    proposal.map(Proposal::approvedBy).orElse(null)));
        }
        return ReportCsv.render(rows);
    }

    /** The SHA-256 of the frozen report, once reviewed. */
    @Transactional(readOnly = true)
    public Optional<String> lockedSha256(UUID runId) {
        return runs.findSignoff(runId).map(Signoff::reportSha256);
    }

    // ---- sign-off ----------------------------------------------------------------------------------------------

    /** The preparer vouches for a COMPLETED run's report. */
    @Transactional
    public void prepare(UUID runId, String actor) {
        ReconRun run = run(runId);
        if (run.status() != RunStatus.COMPLETED) {
            throw new ReconSignoffInvalidException(
                    "run " + runId + " is " + run.status() + "; only a COMPLETED run's report can be prepared");
        }
        Signoff signoff = signoffOf(runId);
        if (signoff.preparedBy() != null) {
            throw new ReconSignoffInvalidException("the report was already prepared by " + signoff.preparedBy());
        }
        if (!runs.prepare(runId, actor, clock.instant())) {
            throw new ReconSignoffInvalidException("the run changed while this request was handled; reload it");
        }
        audit.append(PREPARED, actor, detail(run));
    }

    /**
     * A second person reviews the prepared report: it is rendered with the sign-off filled in, frozen, and hashed.
     *
     * @throws FourEyesViolationException when the reviewer prepared it
     */
    @Transactional
    public void review(UUID runId, String actor) {
        ReconRun run = run(runId);
        Signoff signoff = signoffOf(runId);
        if (signoff.preparedBy() == null) {
            throw new ReconSignoffInvalidException("the report has not been prepared yet");
        }
        if (signoff.reviewedBy() != null) {
            throw new ReconSignoffInvalidException("the report was already reviewed by " + signoff.reviewedBy());
        }
        if (actor.equals(signoff.preparedBy())) {
            throw new FourEyesViolationException("reviewer must differ from preparer");
        }
        Instant now = clock.instant();
        String markdown = ReportMarkdown.render(build(runId)
                .withSignOff(new ReportSignOff(signoff.preparedBy(), signoff.preparedAt(), actor, now, null, true))
                .toDocument());
        String sha = ReconAudit.sha256(markdown);
        if (!runs.review(runId, actor, now, markdown, sha)) {
            throw new ReconSignoffInvalidException("the run changed while this request was handled; reload it");
        }
        Map<String, Object> detail = detail(run);
        detail.put("sha256", sha);
        audit.append(REVIEWED, actor, detail);
    }

    // ---- sections ----------------------------------------------------------------------------------------------

    private List<ReportProof> proofs(String account, List<InvariantResult> results, List<StoredBreak> runBreaks) {
        Map<String, LedgerQueries.TrialBalanceRow> rows = ledger.trialBalance(account).stream()
                .collect(Collectors.toMap(LedgerQueries.TrialBalanceRow::accountCode, r -> r));
        Map<String, Long> effects = breaks.openEffectsByAccount(account);
        List<ReportProof> proofs = new ArrayList<>();
        for (ProofSpec spec : PROOFS) {
            LedgerQueries.TrialBalanceRow row = rows.get(spec.accountCode());
            long balance = row == null ? 0 : row.balanceMinor();
            long explained = effects.getOrDefault(spec.accountCode(), 0L);
            InvariantResult result = result(results, spec.invariant());
            Long external =
                    result == null || result.status() == InvariantStatus.NOT_APPLICABLE ? null : result.expectedMinor();
            int count = (int) runBreaks.stream()
                    .filter(ReconReportService::explains)
                    .filter(b -> b.ledgerEffects().containsKey(spec.accountCode()))
                    .count();
            proofs.add(new ReportProof(
                    spec.accountCode(),
                    row == null ? spec.accountCode() : row.name(),
                    balance,
                    spec.externalLabel(),
                    external,
                    explained,
                    count,
                    external == null ? null : Math.subtractExact(Math.addExact(balance, explained), external)));
        }
        return proofs;
    }

    /** Open breaks and outstanding claims keep their effects (ADR 0007, D9). */
    static boolean explains(StoredBreak b) {
        return b.status().isOpen()
                || (b.status() == BreakStatus.RESOLVED
                        && b.resolutionCode() != null
                        && b.resolutionCode().isClaim());
    }

    private List<ReportLayerResult> matchResults(
            String account,
            List<SettlementLine> lines,
            List<MatchResult> matches,
            List<StoredBreak> runBreaks,
            List<InvariantResult> results) {
        Set<String> seen = new HashSet<>();
        long l1Eligible = lines.stream()
                .filter(l -> seen.add(l.balanceTransactionId()))
                .filter(l -> ReconStats.L1_CATEGORIES.contains(l.category()))
                .count();
        Set<String> inFile = lines.stream()
                .filter(l -> l.category() == ReportingCategory.PAYOUT && l.payoutId() != null)
                .map(SettlementLine::payoutId)
                .collect(Collectors.toSet());
        long l2Eligible = settlements.payoutsForAccount(account).stream()
                .filter(p -> inFile.contains(p.payoutId()) && p.status() == PayoutStatus.PAID)
                .map(SettlementPayout::payoutId)
                .count();
        long l3Eligible = results.stream()
                .filter(r -> L3_INVARIANTS.contains(r.code()) && r.status() != InvariantStatus.NOT_APPLICABLE)
                .count();
        long l3Passed = results.stream()
                .filter(r -> L3_INVARIANTS.contains(r.code()) && r.status() == InvariantStatus.PASS)
                .count();
        return List.of(
                layer(BreakLayer.L1, l1Eligible, matches, EnumSet.of(MatchRule.R1), runBreaks, null),
                layer(BreakLayer.L2, l2Eligible, matches, BANK_AUTO_RULES, runBreaks, null),
                layer(BreakLayer.L3, l3Eligible, matches, EnumSet.noneOf(MatchRule.class), runBreaks, l3Passed));
    }

    /** @param provedCount for L3, the invariants that tie (there are no matches to count) */
    private static ReportLayerResult layer(
            BreakLayer layer,
            long eligible,
            List<MatchResult> matches,
            Set<MatchRule> autoRules,
            List<StoredBreak> runBreaks,
            Long provedCount) {
        long auto = 0;
        long autoMinor = 0;
        long manual = 0;
        for (MatchResult m : matches) {
            if (m.layer() == layer && autoRules.contains(m.rule())) {
                auto++;
                autoMinor = Math.addExact(autoMinor, Math.absExact(m.amountMinor()));
            } else if (m.layer() == layer && m.rule() == MatchRule.MANUAL) {
                manual++;
            }
        }
        long open = 0;
        long openMinor = 0;
        for (StoredBreak b : runBreaks) {
            if (b.layer() == layer && b.status().isOpen()) {
                open++;
                openMinor = Math.addExact(openMinor, b.amountMinor());
            }
        }
        return new ReportLayerResult(
                layer, eligible, provedCount == null ? auto : provedCount, autoMinor, manual, open, openMinor);
    }

    private List<ReportAgingRow> aging(List<StoredBreak> runBreaks, Instant now) {
        Map<BreakType, long[]> buckets = new EnumMap<>(BreakType.class);
        for (StoredBreak b : runBreaks) {
            if (!b.status().isOpen()) {
                continue;
            }
            long[] counts = buckets.computeIfAbsent(b.type(), t -> new long[5]);
            int age = age(b, now);
            counts[AGING_BUCKETS.indexOf(BreakAging.bucket(age))]++;
        }
        List<ReportAgingRow> rows = new ArrayList<>();
        buckets.forEach((type, c) -> rows.add(new ReportAgingRow(type, c[0], c[1], c[2], c[3], c[4])));
        return rows;
    }

    /**
     * Timing differences and outstanding money: captures after the cutoff and payouts in transit (as on the run),
     * unidentified receipts in suspense, and breaks resolved as a claim.
     */
    private List<ReportItem> items(ReconRun run, List<StoredBreak> runBreaks) {
        List<ReportItem> items = new ArrayList<>();
        queries.reconcilingItems(run)
                .forEach(i -> items.add(new ReportItem(i.kind(), i.ref(), i.amountMinor(), i.expectedBy())));
        for (JournalEntry e : journal.findByProcessorAccount(run.processorAccountId())) {
            if (e.type() == EntryType.UNIDENTIFIED_RECEIPT) {
                LocalDate booked = LocalDate.ofInstant(e.effectiveAt(), ZoneOffset.UTC);
                items.add(new ReportItem(
                        "SUSPENSE",
                        "bank line " + e.sourceId(),
                        e.total().amountMinor(),
                        calendar.plusBusinessDays(booked, properties.suspenseMaxAgeBusinessDays())));
            }
        }
        for (StoredBreak b : runBreaks) {
            if (b.status() == BreakStatus.RESOLVED
                    && b.resolutionCode() != null
                    && b.resolutionCode().isClaim()) {
                items.add(new ReportItem("CLAIM_OUTSTANDING", "break " + b.id(), b.amountMinor(), null));
            }
        }
        items.sort(Comparator.comparing(ReportItem::kind).thenComparing(ReportItem::ref));
        return items;
    }

    private List<ReportOpenBreak> topOpenBreaks(List<StoredBreak> runBreaks, Instant now) {
        return runBreaks.stream()
                .filter(b -> b.status().isOpen())
                .sorted(Comparator.comparingLong(StoredBreak::amountMinor)
                        .reversed()
                        .thenComparingLong(StoredBreak::id))
                .limit(TOP_BREAKS)
                .map(b -> new ReportOpenBreak(
                        b.id(), b.type(), b.severity(), b.status(), ref(b), b.amountMinor(), age(b, now), b.slaDueAt()))
                .toList();
    }

    private List<ReportAdjustment> adjustments(List<StoredBreak> runBreaks) {
        List<ReportAdjustment> adjustments = new ArrayList<>();
        for (StoredBreak b : runBreaks) {
            Optional<Proposal> proposal = breaks.findProposal(b.id());
            if (proposal.isEmpty() || proposal.get().adjustmentEntryId() == null) {
                continue;
            }
            Proposal p = proposal.get();
            Optional<JournalEntry> entry = journal.findById(p.adjustmentEntryId());
            adjustments.add(new ReportAdjustment(
                    b.id(),
                    b.type(),
                    p.code(),
                    p.adjustmentEntryId(),
                    entry.map(JournalEntry::type).orElse(null),
                    entry.map(e -> e.total().amountMinor()).orElse(0L),
                    p.proposedBy(),
                    p.proposedAt(),
                    p.approvedBy(),
                    p.approvedAt()));
        }
        return adjustments;
    }

    private ReportSignOff signOff(UUID runId) {
        Signoff s = signoffOf(runId);
        return new ReportSignOff(
                s.preparedBy(),
                s.preparedAt(),
                s.reviewedBy(),
                s.reviewedAt(),
                s.reportSha256(),
                s.reviewedBy() != null);
    }

    // ---- helpers -----------------------------------------------------------------------------------------------

    private ReconRun run(UUID runId) {
        return runs.findRun(runId).orElseThrow(() -> new ReconRunNotFoundException(runId));
    }

    private Signoff signoffOf(UUID runId) {
        return runs.findSignoff(runId).orElse(new Signoff(null, null, null, null, null));
    }

    private int age(StoredBreak b, Instant now) {
        Instant end = b.status().isOpen() || b.resolvedAt() == null ? now : b.resolvedAt();
        return BreakAging.ageBusinessDays(b.openedAt(), end, calendar);
    }

    static boolean identityHolds(FileHeader f) {
        return Math.subtractExact(
                        Math.addExact(f.summary().startingMinor(), f.summary().activityMinor()),
                        f.summary().payoutsMinor())
                == f.summary().endingMinor();
    }

    /** What a break is about: its payment, else its payout, else its bank line. */
    static String ref(StoredBreak b) {
        if (b.paymentId() != null) {
            return b.paymentId();
        }
        if (b.payoutId() != null) {
            return b.payoutId();
        }
        return b.bankLineId() == null ? null : "bank line " + b.bankLineId();
    }

    private static InvariantResult result(List<InvariantResult> results, InvariantCode code) {
        return results.stream().filter(r -> r.code() == code).findFirst().orElse(null);
    }

    private static Map<String, Object> detail(ReconRun run) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("runId", run.id().toString());
        detail.put("processorAccountId", run.processorAccountId());
        return detail;
    }
}
