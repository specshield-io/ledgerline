package com.specshield.ledgerline.domain.recon;

/**
 * BAI2 writer options. {@code slashAfterText} ends 16 and 88 records that carry text with a slash (the BAI2 default
 * omits it, ADR 0007 D6c); {@code physicalRecordLength} is only written into the 01 record. The writer never re-wraps
 * text.
 */
public record Bai2Options(boolean slashAfterText, int physicalRecordLength) {

    public static final Bai2Options DEFAULT = new Bai2Options(false, 80);

    public Bai2Options {
        if (physicalRecordLength < 1) {
            throw new IllegalArgumentException("physicalRecordLength must be positive, was " + physicalRecordLength);
        }
    }
}
