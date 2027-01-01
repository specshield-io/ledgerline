package com.specshield.ledgerline.application;

/** The synthetic MockPay and bank generators are off in this deployment (ledgerline.recon.enabled). */
public class ReconUnavailableException extends RuntimeException {

    public ReconUnavailableException(String message) {
        super(message);
    }
}
