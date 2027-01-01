package com.specshield.ledgerline.domain.recon;

import java.time.LocalTime;
import java.util.Objects;

/**
 * The matcher's settings (ADR 0007, D5 and D9).
 *
 * @param processorCutoffUtc activity created at or after this time on the day before the business date is not yet in
 *     the settlement file
 */
public record ReconPolicy(int arrivalWindowBusinessDays, long sev1ThresholdMinor, LocalTime processorCutoffUtc) {

    public ReconPolicy {
        Objects.requireNonNull(processorCutoffUtc, "processorCutoffUtc");
        if (arrivalWindowBusinessDays < 0) {
            throw new IllegalArgumentException("arrivalWindowBusinessDays must not be negative");
        }
        if (sev1ThresholdMinor <= 0) {
            throw new IllegalArgumentException("sev1ThresholdMinor must be positive");
        }
    }
}
