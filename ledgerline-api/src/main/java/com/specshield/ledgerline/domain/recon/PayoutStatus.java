package com.specshield.ledgerline.domain.recon;

/** A payout is FAILED when a payout_reversal line names it; otherwise PAID. */
public enum PayoutStatus {
    PAID,
    FAILED
}
