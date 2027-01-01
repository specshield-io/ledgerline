package com.specshield.ledgerline.domain.ledger;

/** Journal entry types (ADR 0007, D3). The names are the values allowed in {@code journal_entries.entry_type}. */
public enum EntryType {
    OPENING_BALANCE,
    CAPTURE,
    REFUND,
    DISPUTE,
    FEE_ADJUSTMENT,
    PAYOUT,
    PAYOUT_REVERSAL,
    BANK_DEPOSIT,
    BANK_FEE,
    UNIDENTIFIED_RECEIPT,
    WRITE_OFF,
    REVERSAL
}
