package com.specshield.ledgerline.domain.recon;

/** The settlement file's {@code reporting_category} values (ADR 0007, D6a), modelled on Stripe's. */
public enum ReportingCategory {
    CHARGE("charge"),
    REFUND("refund"),
    DISPUTE("dispute"),
    FEE("fee"),
    PAYOUT("payout"),
    PAYOUT_REVERSAL("payout_reversal");

    private final String wire;

    ReportingCategory(String wire) {
        this.wire = wire;
    }

    /** The value in the CSV and in {@code settlement_lines.reporting_category}. */
    public String wire() {
        return wire;
    }

    /** @throws IllegalArgumentException for an unknown category */
    public static ReportingCategory fromWire(String wire) {
        for (ReportingCategory category : values()) {
            if (category.wire.equals(wire)) {
                return category;
            }
        }
        throw new IllegalArgumentException("unknown reporting_category: " + wire);
    }
}
