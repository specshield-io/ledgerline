package com.specshield.ledgerline.domain.recon;

/** A MockPay settlement or balance CSV that cannot be read; the message names the file and line. */
public class SettlementFormatException extends RuntimeException {

    public SettlementFormatException(String message) {
        super(message);
    }
}
