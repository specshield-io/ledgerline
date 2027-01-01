package com.specshield.ledgerline.domain.recon;

/** The same person tried to be both sides of a four-eyes check (ADR 0007, D10). */
public class FourEyesViolationException extends RuntimeException {

    public FourEyesViolationException() {
        this("approver must differ from proposer");
    }

    /** For other pairs that must differ, such as a report's preparer and reviewer. */
    public FourEyesViolationException(String message) {
        super(message);
    }
}
