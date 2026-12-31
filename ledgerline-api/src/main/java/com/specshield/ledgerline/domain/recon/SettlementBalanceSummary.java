package com.specshield.ledgerline.domain.recon;

/** MockPay's balance summary (ADR 0007, D6b): starting + activity - payouts = ending, in signed cents. */
public record SettlementBalanceSummary(long startingMinor, long activityMinor, long payoutsMinor, long endingMinor) {

    public SettlementBalanceSummary {
        long expected = Math.subtractExact(Math.addExact(startingMinor, activityMinor), payoutsMinor);
        if (expected != endingMinor) {
            throw new IllegalArgumentException("starting " + startingMinor + " + activity " + activityMinor
                    + " - payouts " + payoutsMinor + " = " + expected + ", but ending is " + endingMinor);
        }
    }
}
