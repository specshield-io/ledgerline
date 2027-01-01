package com.specshield.ledgerline.domain.recon;

/** A synthetic bank CSV that cannot be read; the message names the row. */
public class BankCsvFormatException extends RuntimeException {

    public BankCsvFormatException(String message) {
        super(message);
    }
}
