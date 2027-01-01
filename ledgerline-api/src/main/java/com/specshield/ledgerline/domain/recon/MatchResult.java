package com.specshield.ledgerline.domain.recon;

import java.util.Map;
import java.util.UUID;

/**
 * One match: which records the rule tied together, for how much, with a score of 0 to 100 and an explanation.
 *
 * @param amountMinor signed cents: the settlement line's net for L1, the payout amount for L2
 */
public record MatchResult(
        BreakLayer layer,
        MatchRule rule,
        UUID journalEntryId,
        Long settlementLineId,
        String payoutId,
        Long bankLineId,
        long amountMinor,
        int score,
        Map<String, Object> explanation) {

    public MatchResult {
        if (score < 0 || score > 100) {
            throw new IllegalArgumentException("score must be 0 to 100, was " + score);
        }
        explanation = Map.copyOf(explanation);
    }
}
