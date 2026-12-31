package com.specshield.ledgerline.domain.recon;

/** The approver is the person who proposed the resolution (ADR 0007, D10). */
public class FourEyesViolationException extends RuntimeException {

    public FourEyesViolationException() {
        super("approver must differ from proposer");
    }
}
