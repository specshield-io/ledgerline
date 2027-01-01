package com.specshield.ledgerline.domain.recon;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/**
 * Parses the generic synthetic bank CSV of ADR 0007, D6d. The opening balance is the first running balance minus the
 * first amount; the closing balance is the last running balance; every row must continue the running balance.
 */
public final class BankCsvParser {

    private static final int COLUMNS = 9;

    private BankCsvParser() {}

    /** @throws BankCsvFormatException naming the row of the first problem */
    public static BankStatement parse(String content, String accountRef, LocalDate asOfDate) {
        List<String> rows = Csv.lines(content);
        if (rows.isEmpty() || !rows.getFirst().equals(BankCsvWriter.HEADER)) {
            throw new BankCsvFormatException("row 0: unknown header");
        }
        if (rows.size() < 2) {
            throw new BankCsvFormatException("the statement has no rows, so it has no balances");
        }
        List<BankStatementLine> lines = new ArrayList<>();
        long opening = 0;
        long running = 0;
        for (int i = 1; i < rows.size(); i++) {
            try {
                List<String> f = Csv.split(rows.get(i));
                if (f.size() != COLUMNS) {
                    throw new IllegalArgumentException("expected " + COLUMNS + " columns, found " + f.size());
                }
                LocalDate.parse(f.get(0), BankCsvWriter.DATE);
                LocalDate valueDate = LocalDate.parse(f.get(1), BankCsvWriter.DATE);
                long amount = MinorUnits.parse(f.get(3));
                if (!f.get(4).equals("USD")) {
                    throw new IllegalArgumentException("currency must be USD, was " + f.get(4));
                }
                // The BAI2 type code decides the direction; the amount's sign must agree, so zero never does.
                Direction direction = Direction.ofTypeCode(f.get(5));
                if (Long.signum(amount) != (direction == Direction.CREDIT ? 1 : -1)) {
                    throw new IllegalArgumentException(
                            "type " + f.get(5) + " is a " + direction + " but the amount is " + f.get(3));
                }
                long balance = MinorUnits.parse(f.get(8));
                if (i == 1) {
                    opening = Math.subtractExact(balance, amount);
                } else if (Math.addExact(running, amount) != balance) {
                    throw new BankCsvFormatException("row " + i + ": running balance discontinuity: "
                            + MinorUnits.format(running) + " + " + f.get(3) + " is not " + f.get(8));
                }
                running = balance;
                lines.add(new BankStatementLine(
                        null,
                        i,
                        f.get(5),
                        direction,
                        Math.absExact(amount),
                        valueDate,
                        f.get(6),
                        Csv.emptyToNull(f.get(7)),
                        f.get(2),
                        List.of()));
            } catch (IllegalArgumentException | ArithmeticException | DateTimeParseException e) {
                throw new BankCsvFormatException("row " + i + ": " + e.getMessage());
            }
        }
        return new BankStatement(
                BankFormat.CSV,
                null,
                null,
                null,
                null,
                null,
                accountRef,
                asOfDate,
                null,
                null,
                opening,
                running,
                lines);
    }
}
