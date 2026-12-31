package com.specshield.ledgerline.domain.recon;

import java.time.format.DateTimeFormatter;

/**
 * Writes the generic synthetic bank CSV of ADR 0007, D6d: one row per statement line with a signed amount, the BAI2
 * type code and the running balance after it. Dates are {@code MM/dd/yyyy}.
 */
public final class BankCsvWriter {

    public static final String HEADER = "Posting Date,Value Date,Description,Amount,Currency,Type,Bank Reference,"
            + "Customer Reference,Running Balance";
    static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("MM/dd/yyyy");

    private BankCsvWriter() {}

    public static String write(BankStatement statement) {
        StringBuilder sb = new StringBuilder(HEADER).append('\n');
        long running = statement.openingLedgerMinor();
        for (BankStatementLine line : statement.lines()) {
            running = Math.addExact(running, line.signedAmountMinor());
            sb.append(Csv.row(
                    DATE.format(statement.asOfDate()),
                    DATE.format(line.valueDate()),
                    line.fullText(),
                    MinorUnits.format(line.signedAmountMinor()),
                    "USD",
                    line.typeCode(),
                    line.bankRef(),
                    line.customerRef(),
                    MinorUnits.format(running)));
        }
        return sb.toString();
    }
}
