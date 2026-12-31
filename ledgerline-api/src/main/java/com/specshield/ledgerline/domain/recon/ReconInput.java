package com.specshield.ledgerline.domain.recon;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Everything one reconciliation run looks at, for one processor account and business date.
 *
 * @param statementAsOf the bank statement's as-of date, or null when there is no statement: L2 is then skipped
 * @param alreadyMatchedPayoutIds payouts matched to the bank by an earlier pass of the same run
 * @param alreadyConsumedBankLineIds bank lines an earlier pass already matched
 */
public record ReconInput(
        String processorAccountId,
        LocalDate businessDate,
        LocalDate statementAsOf,
        List<LedgerItem> ledgerItems,
        List<SettlementLine> lines,
        List<SettlementPayout> payouts,
        List<BankStatementLine> bankLines,
        Set<String> alreadyMatchedPayoutIds,
        Set<Long> alreadyConsumedBankLineIds,
        BusinessCalendar calendar,
        ReconPolicy policy) {

    public ReconInput {
        Objects.requireNonNull(processorAccountId, "processorAccountId");
        Objects.requireNonNull(businessDate, "businessDate");
        Objects.requireNonNull(calendar, "calendar");
        Objects.requireNonNull(policy, "policy");
        ledgerItems = List.copyOf(ledgerItems);
        lines = List.copyOf(lines);
        payouts = List.copyOf(payouts);
        bankLines = List.copyOf(bankLines);
        alreadyMatchedPayoutIds = Set.copyOf(alreadyMatchedPayoutIds);
        alreadyConsumedBankLineIds = Set.copyOf(alreadyConsumedBankLineIds);
    }
}
