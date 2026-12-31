package com.specshield.ledgerline.domain.recon;

/** How a break was resolved (ADR 0007, D10). */
public enum ResolutionCode {
    MATCHED_MANUALLY,
    MATCHED_LATE,
    BOOKED_ADJUSTMENT,
    WRITE_OFF,
    PSP_ERROR_CLAIMED,
    BANK_ERROR_CLAIMED,
    DUPLICATE_IGNORED;

    /** Claims stay reconciling items, and keep their ledger effects, until the money is recovered (ADR 0007, D9). */
    public boolean isClaim() {
        return this == PSP_ERROR_CLAIMED || this == BANK_ERROR_CLAIMED;
    }
}
