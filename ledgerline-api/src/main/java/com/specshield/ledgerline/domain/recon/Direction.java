package com.specshield.ledgerline.domain.recon;

/** The direction of a bank statement line. {@link #code()} is the value stored in {@code bank_statement_lines}. */
public enum Direction {
    CREDIT("C"),
    DEBIT("D");

    private final String code;

    Direction(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    /** @throws IllegalArgumentException for anything other than {@code "C"} or {@code "D"} */
    public static Direction fromCode(String code) {
        for (Direction direction : values()) {
            if (direction.code.equals(code)) {
                return direction;
            }
        }
        throw new IllegalArgumentException("unknown direction: " + code);
    }

    /**
     * The direction a BAI2 detail type code implies: 100 to 399 are credits, 400 to 699 are debits.
     *
     * @throws IllegalArgumentException for any other code, which cannot appear on a 16 record
     */
    public static Direction ofTypeCode(String typeCode) {
        if (typeCode == null || !typeCode.matches("[0-9]{3}")) {
            throw new IllegalArgumentException("type code must be 3 digits, was " + typeCode);
        }
        int code = Integer.parseInt(typeCode);
        if (code >= 100 && code <= 399) {
            return CREDIT;
        }
        if (code >= 400 && code <= 699) {
            return DEBIT;
        }
        throw new IllegalArgumentException("type code " + typeCode + " is not a credit or debit detail code");
    }
}
