package com.specshield.ledgerline.application;

import com.specshield.ledgerline.application.BreakStore.BreakFilter;
import com.specshield.ledgerline.application.BreakStore.Proposal;
import com.specshield.ledgerline.application.BreakStore.StoredBreak;
import com.specshield.ledgerline.application.ReconRunStore.ReconRun;
import com.specshield.ledgerline.domain.Money;
import com.specshield.ledgerline.domain.OrderStore;
import com.specshield.ledgerline.domain.ledger.AccountCode;
import com.specshield.ledgerline.domain.ledger.EntrySource;
import com.specshield.ledgerline.domain.ledger.JournalEntry;
import com.specshield.ledgerline.domain.ledger.PostingRules;
import com.specshield.ledgerline.domain.recon.BankStatementLine;
import com.specshield.ledgerline.domain.recon.BreakLayer;
import com.specshield.ledgerline.domain.recon.BreakLifecycle;
import com.specshield.ledgerline.domain.recon.BreakStatus;
import com.specshield.ledgerline.domain.recon.BreakTransitionException;
import com.specshield.ledgerline.domain.recon.BreakType;
import com.specshield.ledgerline.domain.recon.LifecycleDecision;
import com.specshield.ledgerline.domain.recon.MatchCandidate;
import com.specshield.ledgerline.domain.recon.MatchResult;
import com.specshield.ledgerline.domain.recon.MatchRule;
import com.specshield.ledgerline.domain.recon.OwnerTeam;
import com.specshield.ledgerline.domain.recon.ResolutionCode;
import com.specshield.ledgerline.domain.recon.SettlementLine;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Operator work on reconciliation breaks (ADR 0007, D10): assign, propose a resolution, approve (four eyes) or reject.
 * Each call is one transaction that checks the break's optimistic {@code version}, applies {@link BreakLifecycle},
 * writes one break event and one audit row ({@code RECON_BREAK_*}, actor {@code operator:<username>}), and, when the
 * break resolves, books its correction through {@link LedgerService} (source {@code RECON_BREAK}) and re-proves the
 * run's L3.
 */
@Service
public class BreakQueueService {

    public static final String SOURCE_RECON_BREAK = "RECON_BREAK";
    static final String SOURCE_BANK_LINE = "BANK_LINE";
    static final String MATCH_REMAINING = "MATCH_REMAINING_CANDIDATE";

    private final BreakStore breaks;
    private final ReconRunStore runs;
    private final SettlementStore settlements;
    private final BankStatementStore statements;
    private final OrderStore orders;
    private final LedgerService ledger;
    private final ReconRunService recon;
    private final ReconAudit audit;
    private final ReconProperties properties;
    private final Clock clock;

    public BreakQueueService(
            BreakStore breaks,
            ReconRunStore runs,
            SettlementStore settlements,
            BankStatementStore statements,
            OrderStore orders,
            LedgerService ledger,
            ReconRunService recon,
            ReconAudit audit,
            ReconProperties properties,
            Clock clock) {
        this.breaks = breaks;
        this.runs = runs;
        this.settlements = settlements;
        this.statements = statements;
        this.orders = orders;
        this.ledger = ledger;
        this.recon = recon;
        this.audit = audit;
        this.properties = properties;
        this.clock = clock;
    }

    /** Routes an OPEN break to a team and starts the investigation. */
    @Transactional
    public void assign(long breakId, long version, OwnerTeam team, String note, String actor) {
        StoredBreak b = current(breakId, version);
        LifecycleDecision d = BreakLifecycle.assign(b.status());
        Instant now = clock.instant();
        changed(breaks.assign(breakId, version, b.status(), d.next(), team, actor, note, now));
        audited("RECON_BREAK_ASSIGNED", b, d.next(), null, note, actor);
    }

    /**
     * Records a resolution. One that needs no approval (neither an adjustment nor a write-off, and below the
     * threshold) is applied at once.
     *
     * @param candidateRef the bank line id a MATCHED_MANUALLY proposal picks
     */
    @Transactional
    public void propose(
            long breakId, long version, ResolutionCode code, String note, String candidateRef, String actor) {
        StoredBreak b = current(breakId, version);
        LifecycleDecision d = BreakLifecycle.propose(
                b.type(),
                b.status(),
                code,
                b.amountMinor(),
                properties.approvalThresholdMinor(),
                b.ledgerEffects(),
                candidateRef);
        if (ResolutionCode.MATCHED_MANUALLY == code) {
            candidate(b, candidateRef);
        }
        Instant now = clock.instant();
        UUID entry = d.requiresApproval() ? null : apply(b, code, candidateRef, actor, now);
        changed(breaks.propose(breakId, version, b.status(), d.next(), code, note, candidateRef, actor, now, entry));
        audited("RECON_BREAK_PROPOSED", b, d.next(), code, note, actor);
        if (!d.requiresApproval()) {
            recon.refreshL3(b.runId());
        }
    }

    /** A second person approves the pending resolution, which is then applied. */
    @Transactional
    public void approve(long breakId, long version, String note, String actor) {
        StoredBreak b = current(breakId, version);
        Proposal proposal = breaks.findProposal(breakId).orElseThrow();
        LifecycleDecision d = BreakLifecycle.approve(b.status(), proposal.code(), proposal.proposedBy(), actor);
        Instant now = clock.instant();
        UUID entry = apply(b, proposal.code(), proposal.candidateRef(), actor, now);
        changed(breaks.approve(breakId, version, d.next(), actor, note, now, entry));
        audited("RECON_BREAK_APPROVED", b, d.next(), proposal.code(), note, actor);
        recon.refreshL3(b.runId());
    }

    /** Sends the pending resolution back for more investigation. */
    @Transactional
    public void reject(long breakId, long version, String note, String actor) {
        StoredBreak b = current(breakId, version);
        Proposal proposal = breaks.findProposal(breakId).orElseThrow();
        LifecycleDecision d = BreakLifecycle.reject(b.status(), note);
        changed(breaks.reject(breakId, version, actor, note, clock.instant()));
        audited("RECON_BREAK_REJECTED", b, d.next(), proposal.code(), note, actor);
    }

    // ---- applying a resolution ---------------------------------------------------------------------------------

    /** Books what the resolution means for the ledger and returns the entry, or null when nothing is booked. */
    UUID apply(StoredBreak b, ResolutionCode code, String candidateRef, String actor, Instant now) {
        return switch (code) {
            case BOOKED_ADJUSTMENT -> post(adjustment(b, now), actor);
            case WRITE_OFF -> post(writeOff(b, now), actor);
            case MATCHED_MANUALLY -> matchManually(b, candidateRef, actor, now);
            case PSP_ERROR_CLAIMED, BANK_ERROR_CLAIMED, DUPLICATE_IGNORED, MATCHED_LATE -> null;
        };
    }

    private UUID post(JournalEntry entry, String actor) {
        return ledger.post(entry, actor).entryId();
    }

    private EntrySource source(StoredBreak b, ResolutionCode code, Instant at) {
        return new EntrySource(ledger.newEntryId(), SOURCE_RECON_BREAK, b.id() + ":" + code, account(b), at);
    }

    private String account(StoredBreak b) {
        return runs.findRun(b.runId()).map(ReconRun::processorAccountId).orElseThrow();
    }

    private JournalEntry adjustment(StoredBreak b, Instant now) {
        EntrySource source = source(b, ResolutionCode.BOOKED_ADJUSTMENT, now);
        return switch (b.type()) {
            case MISSING_IN_LEDGER -> {
                SettlementLine line = line(b);
                yield PostingRules.capture(
                        source,
                        knownOrder(line),
                        line.paymentId(),
                        Money.usd(line.grossMinor()),
                        Money.usd(line.feeMinor()));
            }
            case FEE_MISMATCH -> {
                long delta = Math.subtractExact(b.actualMinor(), b.expectedMinor());
                yield PostingRules.feeAdjustment(source, b.orderId(), b.paymentId(), delta);
            }
            case REFUND_NOT_BOOKED -> {
                SettlementLine line = line(b);
                yield PostingRules.refund(
                        source, knownOrder(line), line.paymentId(), Money.usd(Math.absExact(line.grossMinor())));
            }
            case DISPUTE_NOT_BOOKED -> {
                SettlementLine line = line(b);
                yield PostingRules.dispute(
                        source,
                        knownOrder(line),
                        line.paymentId(),
                        Money.usd(Math.absExact(line.grossMinor())),
                        Money.usd(line.feeMinor()));
            }
            case PAYOUT_REVERSAL_NOT_BOOKED -> {
                SettlementLine line = line(b);
                yield PostingRules.payoutReversal(source, line.relatedPayoutId(), Money.usd(line.grossMinor()));
            }
            case UNEXPECTED_BANK_DEBIT ->
                PostingRules.bankFee(source, Money.usd(bankLine(b).amountMinor()));
            default -> throw new BreakTransitionException("no adjustment is defined for " + b.type());
        };
    }

    private JournalEntry writeOff(StoredBreak b, Instant now) {
        Map.Entry<String, Long> effect = b.ledgerEffects().entrySet().iterator().next();
        return PostingRules.writeOff(
                source(b, ResolutionCode.WRITE_OFF, now), AccountCode.fromCode(effect.getKey()), effect.getValue());
    }

    /**
     * Deposits the payout from the picked bank line, records the MANUAL match, and takes that line out of the other
     * open AMBIGUOUS_MATCH breaks of the run; one left with a single candidate is told to match it.
     */
    private UUID matchManually(StoredBreak b, String candidateRef, String actor, Instant now) {
        MatchCandidate picked = candidate(b, candidateRef);
        long bankLineId = Long.parseLong(picked.ref());
        BankStatementLine line = statements
                .findLine(bankLineId)
                .orElseThrow(() -> new BreakTransitionException("bank line " + bankLineId + " not found"));
        UUID entry = post(
                PostingRules.bankDeposit(
                        new EntrySource(
                                ledger.newEntryId(),
                                SOURCE_BANK_LINE,
                                String.valueOf(bankLineId),
                                account(b),
                                line.valueDate().atStartOfDay(ZoneOffset.UTC).toInstant()),
                        b.payoutId(),
                        Money.usd(line.amountMinor())),
                actor);
        runs.insertMatches(
                b.runId(),
                List.of(new MatchResult(
                        BreakLayer.L2,
                        MatchRule.MANUAL,
                        null,
                        null,
                        b.payoutId(),
                        bankLineId,
                        line.amountMinor(),
                        picked.score(),
                        Map.of("candidate", picked.ref(), "breakId", b.id()))),
                actor,
                now);
        for (StoredBreak sibling :
                breaks.findByRun(b.runId(), new BreakFilter(null, BreakType.AMBIGUOUS_MATCH, null))) {
            if (sibling.id() == b.id() || !sibling.status().isOpen()) {
                continue;
            }
            List<MatchCandidate> left = sibling.candidates().stream()
                    .filter(c -> !c.ref().equals(picked.ref()))
                    .toList();
            if (left.size() != sibling.candidates().size()) {
                breaks.replaceCandidates(
                        sibling.id(), left, left.size() == 1 ? MATCH_REMAINING : sibling.suggestedAction());
            }
        }
        return entry;
    }

    private static MatchCandidate candidate(StoredBreak b, String candidateRef) {
        return b.candidates().stream()
                .filter(c -> c.ref().equals(candidateRef))
                .findFirst()
                .orElseThrow(() -> new BreakTransitionException(
                        "candidate " + candidateRef + " is not one of break " + b.id() + "'s candidates"));
    }

    private SettlementLine line(StoredBreak b) {
        if (b.settlementLineId() == null) {
            throw new BreakTransitionException("break " + b.id() + " has no settlement line to book from");
        }
        return settlements.findLine(b.settlementLineId()).orElseThrow();
    }

    private BankStatementLine bankLine(StoredBreak b) {
        if (b.bankLineId() == null) {
            throw new BreakTransitionException("break " + b.id() + " has no bank line to book from");
        }
        return statements.findLine(b.bankLineId()).orElseThrow();
    }

    /** The line's order when Ledgerline knows it; processor data can name orders it never saw. */
    private UUID knownOrder(SettlementLine line) {
        return line.orderId() != null && orders.findById(line.orderId()).isPresent() ? line.orderId() : null;
    }

    // ---- shared --------------------------------------------------------------------------------------------------

    private StoredBreak current(long breakId, long version) {
        StoredBreak b = breaks.findById(breakId).orElseThrow(() -> new ReconBreakNotFoundException(breakId));
        if (b.version() != version) {
            throw stale(breakId, version, b.version());
        }
        return b;
    }

    private static BreakTransitionException stale(long breakId, long given, long actual) {
        return new BreakTransitionException(
                "break " + breakId + " has changed: version " + given + " is stale, the current version is " + actual);
    }

    private static void changed(boolean updated) {
        if (!updated) {
            throw new BreakTransitionException("the break changed while this request was handled; reload it");
        }
    }

    private void audited(String kind, StoredBreak b, BreakStatus to, ResolutionCode code, String note, String actor) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("breakId", b.id());
        detail.put("runId", b.runId().toString());
        detail.put("breakType", b.type().name());
        detail.put("from", b.status().name());
        detail.put("to", to.name());
        detail.put("code", code == null ? null : code.name());
        detail.put("note", note);
        audit.append(kind, actor, detail);
    }
}
