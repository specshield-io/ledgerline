package com.specshield.ledgerline.domain.recon;

/**
 * The 18 break types with layer, default severity, owner and SLA in business days (ADR 0007, D9). A SpecShield demo
 * policy, not an industry standard. {@code PAYOUT_IN_TRANSIT} has no SLA of its own: it is due by its expected-by date.
 */
public enum BreakType {
    MISSING_IN_LEDGER(BreakLayer.L1, Severity.SEV2, OwnerTeam.ENGINEERING, 1),
    MISSING_AT_PROCESSOR(BreakLayer.L1, Severity.SEV2, OwnerTeam.PAYMENTS_OPS, 2),
    AMOUNT_MISMATCH(BreakLayer.L1, Severity.SEV2, OwnerTeam.ENGINEERING, 2),
    FEE_MISMATCH(BreakLayer.L1, Severity.SEV3, OwnerTeam.ACCOUNTING, 5),
    REFUND_NOT_BOOKED(BreakLayer.L1, Severity.SEV2, OwnerTeam.ACCOUNTING, 2),
    DISPUTE_NOT_BOOKED(BreakLayer.L1, Severity.SEV2, OwnerTeam.RISK, 1),
    PAYOUT_REVERSAL_NOT_BOOKED(BreakLayer.L1, Severity.SEV1, OwnerTeam.PAYMENTS_OPS, 1),
    DUPLICATE_SETTLEMENT_LINE(BreakLayer.L1, Severity.SEV3, OwnerTeam.PAYMENTS_OPS, 5),
    PAYOUT_NETTING_DIFFERENCE(BreakLayer.L2, Severity.SEV2, OwnerTeam.PAYMENTS_OPS, 2),
    PAYOUT_IN_TRANSIT(BreakLayer.L2, Severity.SEV4, OwnerTeam.PAYMENTS_OPS, null),
    PAYOUT_OVERDUE(BreakLayer.L2, Severity.SEV2, OwnerTeam.PAYMENTS_OPS, 1),
    PAYOUT_AMOUNT_MISMATCH(BreakLayer.L2, Severity.SEV2, OwnerTeam.PAYMENTS_OPS, 2),
    AMBIGUOUS_MATCH(BreakLayer.L2, Severity.SEV3, OwnerTeam.PAYMENTS_OPS, 2),
    UNEXPECTED_BANK_CREDIT(BreakLayer.L2, Severity.SEV3, OwnerTeam.PAYMENTS_OPS, 2),
    UNEXPECTED_BANK_DEBIT(BreakLayer.L2, Severity.SEV2, OwnerTeam.PAYMENTS_OPS, 1),
    CLEARING_NOT_EXPLAINED(BreakLayer.L3, Severity.SEV1, OwnerTeam.ENGINEERING, 1),
    CASH_VARIANCE(BreakLayer.L3, Severity.SEV1, OwnerTeam.ACCOUNTING, 1),
    SUSPENSE_AGED(BreakLayer.L3, Severity.SEV2, OwnerTeam.ACCOUNTING, 2);

    private final BreakLayer layer;
    private final Severity defaultSeverity;
    private final OwnerTeam owner;
    private final Integer slaBusinessDays;

    BreakType(BreakLayer layer, Severity defaultSeverity, OwnerTeam owner, Integer slaBusinessDays) {
        this.layer = layer;
        this.defaultSeverity = defaultSeverity;
        this.owner = owner;
        this.slaBusinessDays = slaBusinessDays;
    }

    public BreakLayer layer() {
        return layer;
    }

    public Severity defaultSeverity() {
        return defaultSeverity;
    }

    public OwnerTeam owner() {
        return owner;
    }

    /** Business days from opening to the SLA, or null for {@code PAYOUT_IN_TRANSIT} (due by its expected-by date). */
    public Integer slaBusinessDays() {
        return slaBusinessDays;
    }
}
