package com.specshield.ledgerline.application;

/** The run has no further bank day to deliver. */
public class ReconBankDayUnavailableException extends RuntimeException {

    public ReconBankDayUnavailableException(String message) {
        super(message);
    }
}
