package com.specshield.ledgerline.domain.recon;

/** Break statuses (ADR 0007, D10). */
public enum BreakStatus {
    OPEN,
    IN_TRANSIT,
    INVESTIGATING,
    PENDING_APPROVAL,
    RESOLVED,
    AUTO_CLEARED,
    WRITTEN_OFF;

    /** Whether the break still needs work: OPEN, IN_TRANSIT, INVESTIGATING or PENDING_APPROVAL. */
    public boolean isOpen() {
        return this == OPEN || this == IN_TRANSIT || this == INVESTIGATING || this == PENDING_APPROVAL;
    }
}
