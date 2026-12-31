package com.specshield.ledgerline.domain.recon;

/** No reconciliation scenario has this slug. */
public class UnknownReconScenarioException extends RuntimeException {

    public UnknownReconScenarioException(String slug) {
        super("unknown reconciliation scenario: " + slug);
    }
}
