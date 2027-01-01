package com.specshield.ledgerline.domain.recon;

/** Reconciliation layers (ADR 0007, D8): L1 ledger vs processor, L2 payout vs bank, L3 the balance proof. */
public enum BreakLayer {
    L1,
    L2,
    L3
}
