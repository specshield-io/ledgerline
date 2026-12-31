package com.specshield.ledgerline.domain.recon;

import java.time.LocalDate;
import java.util.List;

/**
 * One bank statement a scenario delivers.
 *
 * @param byteIdenticalResendOfPrevious the bank sends the previous file again, byte for byte
 */
public record BankDay(
        LocalDate asOf, Integer groupStatus, boolean byteIdenticalResendOfPrevious, List<BankActivity> lines) {

    public BankDay {
        lines = List.copyOf(lines);
    }
}
