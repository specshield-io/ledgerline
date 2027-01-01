package com.specshield.ledgerline.domain.recon;

import com.specshield.ledgerline.domain.ledger.EntryType;
import java.time.LocalDate;
import java.util.Objects;

/** A journal entry the run should book for a bank line: BANK_DEPOSIT (with its payout) or UNIDENTIFIED_RECEIPT. */
public record PostingRequest(EntryType type, String payoutId, Long bankLineId, long amountMinor, LocalDate valueDate) {

    public PostingRequest {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(valueDate, "valueDate");
        if (type != EntryType.BANK_DEPOSIT && type != EntryType.UNIDENTIFIED_RECEIPT) {
            throw new IllegalArgumentException("only BANK_DEPOSIT and UNIDENTIFIED_RECEIPT are requested, not " + type);
        }
        if (amountMinor <= 0) {
            throw new IllegalArgumentException("amount must be positive, was " + amountMinor);
        }
    }
}
