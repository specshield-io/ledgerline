package com.specshield.ledgerline.application;

/** No reconciliation break has this id. */
public class ReconBreakNotFoundException extends RuntimeException {

    public ReconBreakNotFoundException(long breakId) {
        super("reconciliation break " + breakId + " not found");
    }
}
