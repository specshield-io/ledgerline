package com.specshield.ledgerline.application;

/** A settlement file or bank statement was rejected: unparseable, or its control totals do not add up. */
public class ReconIngestException extends RuntimeException {

    public ReconIngestException(String message, Throwable cause) {
        super(message, cause);
    }

    public ReconIngestException(String message) {
        super(message);
    }
}
