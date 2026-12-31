package com.specshield.ledgerline.domain.recon;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * One transaction on the synthetic bank statement: a BAI2 16 record (with its 88 continuations) or a CSV row. The
 * amount is positive; {@link #direction()} says which way it moves the account.
 *
 * @param id the database id once stored, otherwise null
 * @param text the text of the 16 record (or the CSV description)
 * @param continuations the texts of the 88 records that continue it, in order
 */
public record BankStatementLine(
        Long id,
        int lineNo,
        String typeCode,
        Direction direction,
        long amountMinor,
        LocalDate valueDate,
        String bankRef,
        String customerRef,
        String text,
        List<String> continuations) {

    public BankStatementLine {
        Objects.requireNonNull(typeCode, "typeCode");
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(valueDate, "valueDate");
        Objects.requireNonNull(bankRef, "bankRef");
        Objects.requireNonNull(text, "text");
        if (lineNo < 1) {
            throw new IllegalArgumentException("lineNo must be at least 1, was " + lineNo);
        }
        if (amountMinor <= 0) {
            throw new IllegalArgumentException("amount must be positive, was " + amountMinor);
        }
        continuations = continuations == null ? List.of() : List.copyOf(continuations);
    }

    /** The text and every continuation, joined by single spaces. Matching always uses this. */
    public String fullText() {
        return Stream.concat(Stream.of(text), continuations.stream())
                .filter(s -> !s.isEmpty())
                .collect(Collectors.joining(" "));
    }

    /** Credits positive, debits negative. */
    public long signedAmountMinor() {
        return direction == Direction.CREDIT ? amountMinor : Math.negateExact(amountMinor);
    }
}
