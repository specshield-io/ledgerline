package com.specshield.ledgerline.domain.ledger;

import com.specshield.ledgerline.domain.Money;

/**
 * The synthetic MockPay fee schedule (ADR 0007, D3): a rate in basis points plus a fixed fee per capture, in integer
 * cents rounded half up. MockPay waives the fee on a micro-payment whose scheduled fee would be at least the gross
 * amount, so every capture keeps a positive receivable. A SpecShield demo rule, not any processor's pricing.
 */
public record FeeSchedule(int feeBps, long feeFixedMinor) {

    /** 290 bps + 30 cents. */
    public static final FeeSchedule DEFAULT = new FeeSchedule(290, 30);

    private static final long BPS_PER_UNIT = 10_000;
    private static final long HALF_UP = BPS_PER_UNIT / 2;

    public FeeSchedule {
        if (feeBps < 0 || feeBps > BPS_PER_UNIT) {
            throw new IllegalArgumentException("feeBps must be between 0 and 10000, was " + feeBps);
        }
        if (feeFixedMinor < 0) {
            throw new IllegalArgumentException("feeFixedMinor must not be negative, was " + feeFixedMinor);
        }
    }

    /**
     * {@code (gross * feeBps + 5000) / 10000 + feeFixedMinor}, or zero (waived) when that is not smaller than the gross
     * amount.
     *
     * @throws ArithmeticException if an intermediate value overflows {@code long}
     */
    public Money feeFor(Money gross) {
        long scaled = Math.addExact(Math.multiplyExact(gross.amountMinor(), (long) feeBps), HALF_UP);
        long fee = Math.addExact(scaled / BPS_PER_UNIT, feeFixedMinor);
        return new Money(fee < gross.amountMinor() ? fee : 0, gross.currency());
    }
}
