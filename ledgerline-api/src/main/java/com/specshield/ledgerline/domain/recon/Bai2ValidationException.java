package com.specshield.ledgerline.domain.recon;

/** A BAI2 file the demo cannot accept, with a machine-readable reason and the 1-based physical record. */
public class Bai2ValidationException extends RuntimeException {

    public enum Reason {
        CONTROL_TOTAL_MISMATCH_49,
        RECORD_COUNT_MISMATCH_49,
        CONTROL_TOTAL_MISMATCH_98,
        RECORD_COUNT_MISMATCH_98,
        CONTROL_TOTAL_MISMATCH_99,
        RECORD_COUNT_MISMATCH_99,
        SUMMARY_MISMATCH_100,
        SUMMARY_MISMATCH_400,
        BALANCE_IDENTITY_FAILED,
        UNKNOWN_RECORD,
        MALFORMED_RECORD,
        MULTI_ACCOUNT_UNSUPPORTED
    }

    private final Reason reason;
    private final int record;

    public Bai2ValidationException(Reason reason, int record, String message) {
        super(reason + " at record " + record + ": " + message);
        this.reason = reason;
        this.record = record;
    }

    public Reason reason() {
        return reason;
    }

    /** The 1-based physical record (line) where the problem was found. */
    public int record() {
        return record;
    }
}
