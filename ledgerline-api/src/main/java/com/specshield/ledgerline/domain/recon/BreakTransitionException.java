package com.specshield.ledgerline.domain.recon;

/** The break cannot make this transition; the message says why. */
public class BreakTransitionException extends RuntimeException {

    public BreakTransitionException(String reason) {
        super(reason);
    }
}
