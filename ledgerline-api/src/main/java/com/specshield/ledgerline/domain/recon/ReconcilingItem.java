package com.specshield.ledgerline.domain.recon;

/**
 * A known, explained timing difference, not a break: {@code CAPTURED_AFTER_CUTOFF} (booked after MockPay's cutoff, so
 * in the next file) or {@code IN_TRANSIT} (a payout not yet due at the bank).
 */
public record ReconcilingItem(String kind, String ref, long amountMinor, java.time.LocalDate expectedBy) {

    public static final String CAPTURED_AFTER_CUTOFF = "CAPTURED_AFTER_CUTOFF";
    public static final String IN_TRANSIT = "IN_TRANSIT";
}
