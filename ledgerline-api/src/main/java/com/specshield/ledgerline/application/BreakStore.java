package com.specshield.ledgerline.application;

import com.specshield.ledgerline.domain.recon.BreakDraft;
import com.specshield.ledgerline.domain.recon.BreakLayer;
import com.specshield.ledgerline.domain.recon.BreakStatus;
import com.specshield.ledgerline.domain.recon.BreakType;
import com.specshield.ledgerline.domain.recon.MatchCandidate;
import com.specshield.ledgerline.domain.recon.OwnerTeam;
import com.specshield.ledgerline.domain.recon.ResolutionCode;
import com.specshield.ledgerline.domain.recon.RuleAttempt;
import com.specshield.ledgerline.domain.recon.Severity;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Port: reconciliation breaks and their event history (ADR 0007, D9 and D10). Writes join the caller's transaction;
 * every status change writes a {@code recon_break_events} row with it.
 */
public interface BreakStore {

    /** A break to store, with the SLA the run computed for it. */
    record NewBreak(BreakDraft draft, Instant slaDueAt) {}

    /** Optional filters; null means any. */
    record BreakFilter(BreakStatus status, BreakType type, BreakLayer layer) {
        public static final BreakFilter ANY = new BreakFilter(null, null, null);
    }

    record StoredBreak(
            long id,
            UUID runId,
            BreakLayer layer,
            BreakType type,
            Severity severity,
            BreakStatus status,
            OwnerTeam ownerTeam,
            UUID orderId,
            String paymentId,
            String payoutId,
            UUID journalEntryId,
            Long settlementLineId,
            Long bankLineId,
            Long expectedMinor,
            Long actualMinor,
            Map<String, Long> ledgerEffects,
            Instant openedAt,
            LocalDate expectedBy,
            Instant slaDueAt,
            String suggestedAction,
            List<MatchCandidate> candidates,
            List<RuleAttempt> rulesTried,
            ResolutionCode resolutionCode,
            Instant resolvedAt,
            long version) {

        /** abs(actual - expected) when both are known, otherwise abs of whichever is known. */
        public long amountMinor() {
            return BreakDraft.amount(expectedMinor, actualMinor);
        }
    }

    /**
     * Stores the breaks of one run, each with an OPENED event, and returns their ids in the same order. The owner team
     * is the break type's.
     */
    List<Long> insertBreaks(UUID runId, List<NewBreak> breaks, String actor, Instant openedAt);

    /** The run's breaks by id. */
    List<StoredBreak> findByRun(UUID runId, BreakFilter filter);

    Optional<StoredBreak> findById(long id);

    /** One entry of a break's history. */
    record BreakEvent(String event, String fromStatus, String toStatus, String actor, String note, Instant createdAt) {}

    /** The break's history, oldest first. */
    List<BreakEvent> events(long breakId);

    /**
     * The ledger effects of the account's breaks, summed per account code: breaks in an open status, and RESOLVED
     * breaks closed as a PSP or bank claim, which stay reconciling items until the money is recovered.
     */
    Map<String, Long> openEffectsByAccount(String processorAccountId);

    /** Open L2 breaks that name the payout, oldest first. */
    List<StoredBreak> findOpenL2ByPayout(String payoutId);

    /**
     * Closes an open break as AUTO_CLEARED with an AUTO_CLEARED event.
     *
     * @param code the resolution code, or null when none applies (an L3 balance that ties again)
     * @throws IllegalStateException if the break is not open
     */
    void autoClear(long breakId, ResolutionCode code, String actor, String note, Instant at);

    /**
     * Turns an in-transit payout that missed its window into an OPEN, SEV2 PAYOUT_OVERDUE, with an ESCALATED event.
     *
     * @throws IllegalStateException if the break is not IN_TRANSIT
     */
    void escalateToOverdue(long breakId, Instant slaDueAt, String actor, String note, Instant at);
}
