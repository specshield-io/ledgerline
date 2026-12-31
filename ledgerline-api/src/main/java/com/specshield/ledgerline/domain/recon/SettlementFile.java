package com.specshield.ledgerline.domain.recon;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

/** A parsed MockPay settlement: the itemized lines and the balance summary for one processor account and day. */
public record SettlementFile(
        String processorAccountId,
        LocalDate businessDate,
        String fileName,
        List<SettlementLine> lines,
        SettlementBalanceSummary summary) {

    public SettlementFile {
        Objects.requireNonNull(processorAccountId, "processorAccountId");
        Objects.requireNonNull(businessDate, "businessDate");
        Objects.requireNonNull(fileName, "fileName");
        Objects.requireNonNull(summary, "summary");
        lines = List.copyOf(lines);
    }
}
