package com.specshield.ledgerline.domain.recon;

import com.specshield.ledgerline.domain.ledger.EntryType;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A journal entry seen the way MockPay's settlement file shows money: signed gross, fee and net cents from the
 * processor balance's point of view (a capture is positive, a refund negative).
 */
public record LedgerItem(
        UUID entryId,
        EntryType type,
        String paymentId,
        String payoutId,
        UUID orderId,
        long grossMinor,
        long feeMinor,
        long netMinor,
        Instant effectiveAt) {

    public LedgerItem {
        Objects.requireNonNull(entryId, "entryId");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(effectiveAt, "effectiveAt");
        if (netMinor != Math.subtractExact(grossMinor, feeMinor)) {
            throw new IllegalArgumentException(
                    "net " + netMinor + " must equal gross " + grossMinor + " - fee " + feeMinor);
        }
    }
}
