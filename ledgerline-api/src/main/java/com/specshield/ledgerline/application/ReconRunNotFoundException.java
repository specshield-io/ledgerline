package com.specshield.ledgerline.application;

import java.util.UUID;

/** No reconciliation run has this id. */
public class ReconRunNotFoundException extends RuntimeException {

    public ReconRunNotFoundException(UUID runId) {
        super("reconciliation run " + runId + " not found");
    }
}
