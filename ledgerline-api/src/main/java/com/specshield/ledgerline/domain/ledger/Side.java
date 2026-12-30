package com.specshield.ledgerline.domain.ledger;

/** The side of a journal line. {@link #code()} is the value stored in {@code journal_lines.side}. */
public enum Side {
    DEBIT("D"),
    CREDIT("C");

    private final String code;

    Side(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    /** The other side: a reversal books every line on its opposite side. */
    public Side opposite() {
        return this == DEBIT ? CREDIT : DEBIT;
    }

    /** @throws IllegalArgumentException for anything other than {@code "D"} or {@code "C"} */
    public static Side fromCode(String code) {
        for (Side side : values()) {
            if (side.code.equals(code)) {
                return side;
            }
        }
        throw new IllegalArgumentException("unknown side: " + code);
    }
}
