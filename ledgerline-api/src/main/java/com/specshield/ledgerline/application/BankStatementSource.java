package com.specshield.ledgerline.application;

import com.specshield.ledgerline.domain.recon.BankFormat;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

/**
 * Port: where bank statements come from (ADR 0007, D6c and D6d). The only implementation is the gated synthetic bank
 * generator; there is no real bank behind it.
 */
public interface BankStatementSource {

    GeneratedBankStatement generate(BankStatementRequest request);

    /**
     * @param groupStatus BAI2 group status, 1 (update) when null, 3 for a correction
     */
    record BankStatementRequest(
            String processorAccountId,
            String accountRef,
            LocalDate asOfDate,
            BankFormat format,
            long openingMinor,
            Integer groupStatus,
            List<BankActivity> lines) {

        public BankStatementRequest {
            Objects.requireNonNull(processorAccountId, "processorAccountId");
            Objects.requireNonNull(accountRef, "accountRef");
            Objects.requireNonNull(asOfDate, "asOfDate");
            Objects.requireNonNull(format, "format");
            lines = List.copyOf(lines);
        }
    }

    /**
     * One statement line. The BAI2 type code gives the direction.
     *
     * @param amountMinor positive cents
     */
    record BankActivity(
            String typeCode,
            long amountMinor,
            LocalDate valueDate,
            String bankRef,
            String customerRef,
            String text,
            List<String> continuations) {}

    record GeneratedBankStatement(String fileName, BankFormat format, String content) {}
}
