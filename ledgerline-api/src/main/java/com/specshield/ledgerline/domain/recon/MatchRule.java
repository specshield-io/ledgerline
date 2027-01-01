package com.specshield.ledgerline.domain.recon;

/**
 * Matching rules (ADR 0007, D8): R1 payment id and entry type, R2 payout reference in the bank line, R3 payout netting,
 * R4 amount and arrival window, MANUAL an operator's match.
 */
public enum MatchRule {
    R1,
    R2,
    R3,
    R4,
    MANUAL
}
