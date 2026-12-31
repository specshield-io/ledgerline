package com.specshield.ledgerline.domain.recon;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

/**
 * One row of MockPay's itemized settlement file (ADR 0007, D6a). Amounts are signed cents with {@code net = gross -
 * fee}. A row with no {@code payoutId} is unsettled: it sits in MockPay's ending balance.
 *
 * @param id the database id once stored, otherwise null
 * @param lineNo the 1-based data row in the file
 * @param payoutEffectiveAt when the payout this row belongs to takes effect, null if unsettled
 * @param relatedPayoutId on a payout_reversal row, the payout that failed
 */
public record SettlementLine(
        Long id,
        int lineNo,
        String balanceTransactionId,
        String payoutId,
        Instant payoutEffectiveAt,
        ReportingCategory category,
        String paymentId,
        UUID orderId,
        long grossMinor,
        long feeMinor,
        long netMinor,
        Instant createdAt,
        LocalDate availableOn,
        String description,
        String traceId,
        String relatedPayoutId) {

    public SettlementLine {
        Objects.requireNonNull(balanceTransactionId, "balanceTransactionId");
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(availableOn, "availableOn");
        Objects.requireNonNull(description, "description");
        if (lineNo < 1) {
            throw new IllegalArgumentException("lineNo must be at least 1, was " + lineNo);
        }
        if (netMinor != Math.subtractExact(grossMinor, feeMinor)) {
            throw new IllegalArgumentException(
                    "net " + netMinor + " must equal gross " + grossMinor + " - fee " + feeMinor);
        }
        createdAt = createdAt.truncatedTo(ChronoUnit.MICROS);
        payoutEffectiveAt = payoutEffectiveAt == null ? null : payoutEffectiveAt.truncatedTo(ChronoUnit.MICROS);
    }
}
