package com.specshield.ledgerline.application;

/** The run's report cannot be prepared or reviewed in its current state; the message says why. */
public class ReconSignoffInvalidException extends RuntimeException {

    public ReconSignoffInvalidException(String message) {
        super(message);
    }
}
