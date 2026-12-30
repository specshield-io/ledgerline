package com.specshield.ledgerline.domain.ledger;

/** The outcome of one invariant check. NOT_APPLICABLE when the outside figure it needs does not exist yet. */
public enum InvariantStatus {
    PASS,
    FAIL,
    NOT_APPLICABLE
}
