package com.specshield.ledgerline.domain.recon;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Objects;

/**
 * A synthetic bank statement for one account and day (ADR 0007, D6c and D6d). Balances are signed cents. The file
 * header fields ({@code senderId} to {@code fileId}) and the group fields are null for a CSV statement.
 */
public record BankStatement(
        BankFormat format,
        String senderId,
        String receiverId,
        LocalDate creationDate,
        LocalTime creationTime,
        String fileId,
        String accountRef,
        LocalDate asOfDate,
        Integer groupStatus,
        Integer asOfModifier,
        long openingLedgerMinor,
        long closingLedgerMinor,
        List<BankStatementLine> lines) {

    public BankStatement {
        Objects.requireNonNull(format, "format");
        Objects.requireNonNull(accountRef, "accountRef");
        Objects.requireNonNull(asOfDate, "asOfDate");
        lines = List.copyOf(lines);
        long expected = Math.subtractExact(Math.addExact(openingLedgerMinor, creditsMinor(lines)), debitsMinor(lines));
        if (expected != closingLedgerMinor) {
            throw new IllegalArgumentException("opening " + openingLedgerMinor + " + credits - debits = " + expected
                    + ", but closing is " + closingLedgerMinor);
        }
    }

    public long creditsMinor() {
        return creditsMinor(lines);
    }

    public long debitsMinor() {
        return debitsMinor(lines);
    }

    public long creditCount() {
        return lines.stream().filter(l -> l.direction() == Direction.CREDIT).count();
    }

    public long debitCount() {
        return lines.stream().filter(l -> l.direction() == Direction.DEBIT).count();
    }

    static long creditsMinor(List<BankStatementLine> lines) {
        return sum(lines, Direction.CREDIT);
    }

    static long debitsMinor(List<BankStatementLine> lines) {
        return sum(lines, Direction.DEBIT);
    }

    private static long sum(List<BankStatementLine> lines, Direction direction) {
        long total = 0;
        for (BankStatementLine line : lines) {
            if (line.direction() == direction) {
                total = Math.addExact(total, line.amountMinor());
            }
        }
        return total;
    }
}
