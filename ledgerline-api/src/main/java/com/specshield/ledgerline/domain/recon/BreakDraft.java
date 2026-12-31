package com.specshield.ledgerline.domain.recon;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * A break the matcher found, before it is stored.
 *
 * @param ledgerEffects account code to signed, debit-positive cents on the clearing accounts (1000, 1010, 1100): how
 *     far booking the correction would move each, which is what invariants I7 to I9 add to the ledger balance
 */
public record BreakDraft(
        BreakLayer layer,
        BreakType type,
        Severity severity,
        BreakStatus initialStatus,
        UUID orderId,
        String paymentId,
        String payoutId,
        UUID journalEntryId,
        Long settlementLineId,
        Long bankLineId,
        Long expectedMinor,
        Long actualMinor,
        Map<String, Long> ledgerEffects,
        LocalDate expectedBy,
        String suggestedAction,
        List<MatchCandidate> candidates,
        List<RuleAttempt> rulesTried) {

    public BreakDraft {
        Objects.requireNonNull(layer, "layer");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(initialStatus, "initialStatus");
        ledgerEffects = Map.copyOf(ledgerEffects);
        candidates = List.copyOf(candidates);
        rulesTried = List.copyOf(rulesTried);
    }

    /** abs(actual - expected) when both are known, otherwise abs of whichever is known, otherwise 0. */
    public long amountMinor() {
        return BreakDraft.amount(expectedMinor, actualMinor);
    }

    public static long amount(Long expected, Long actual) {
        if (expected != null && actual != null) {
            return Math.absExact(Math.subtractExact(actual, expected));
        }
        Long known = expected != null ? expected : actual;
        return known == null ? 0 : Math.absExact(known);
    }
}
