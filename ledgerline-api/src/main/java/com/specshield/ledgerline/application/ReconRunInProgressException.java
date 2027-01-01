package com.specshield.ledgerline.application;

/** Another reconciliation run holds the account's lock ({@code recon-run-<account>}, ADR 0007, D13). */
public class ReconRunInProgressException extends RuntimeException {

    private final String processorAccountId;

    public ReconRunInProgressException(String processorAccountId) {
        super("another reconciliation run for " + processorAccountId + " is in progress");
        this.processorAccountId = processorAccountId;
    }

    public String processorAccountId() {
        return processorAccountId;
    }
}
