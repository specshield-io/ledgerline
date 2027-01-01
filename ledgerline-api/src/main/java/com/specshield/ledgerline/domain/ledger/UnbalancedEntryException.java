package com.specshield.ledgerline.domain.ledger;

/** A journal entry that would break double entry: fewer than two lines, debits not equal to credits, mixed currencies. */
public class UnbalancedEntryException extends RuntimeException {

    public UnbalancedEntryException(String message) {
        super(message);
    }
}
