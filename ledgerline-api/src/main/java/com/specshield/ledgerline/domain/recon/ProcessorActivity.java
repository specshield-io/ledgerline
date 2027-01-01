package com.specshield.ledgerline.domain.recon;

import java.time.Instant;
import java.util.UUID;

/**
 * One planned processor balance transaction, the input of MockPay's settlement file. Amounts are signed cents.
 *
 * @param payoutId the payout that settles it, or null when it is unsettled
 */
public record ProcessorActivity(
        String balanceTransactionId,
        ReportingCategory category,
        String paymentId,
        UUID orderId,
        long grossMinor,
        long feeMinor,
        Instant createdAt,
        String payoutId,
        String relatedPayoutId,
        String description) {}
