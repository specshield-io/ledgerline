package com.specshield.ledgerline.domain.recon;

import java.time.Instant;

/**
 * One planned MockPay payout.
 *
 * @param amountOverrideMinor the payout row's net to write instead of {@code -sum(net)} of its lines, or null
 */
public record PayoutPlan(String payoutId, Instant effectiveAt, String traceId, Long amountOverrideMinor) {}
