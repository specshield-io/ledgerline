package com.specshield.ledgerline.domain.recon;

import java.time.LocalDate;
import java.util.List;

/**
 * One planned bank statement line. The BAI2 type code gives the direction.
 *
 * @param amountMinor positive cents
 */
public record BankActivity(
        String typeCode,
        long amountMinor,
        LocalDate valueDate,
        String bankRef,
        String customerRef,
        String text,
        List<String> continuations) {

    public BankActivity {
        continuations = continuations == null ? List.of() : List.copyOf(continuations);
    }

    /** Credits positive, debits negative, by type code. */
    public long signedAmountMinor() {
        return Direction.ofTypeCode(typeCode) == Direction.CREDIT ? amountMinor : Math.negateExact(amountMinor);
    }
}
