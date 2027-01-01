package com.specshield.ledgerline.domain.ledger;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A snapshot of the figures the invariants need, gathered by the application layer. Balances and effects are
 * debit-positive cents keyed by account code. The outside figures are null until a settlement file or bank statement
 * exists.
 *
 * @param accountBalancesMinor balances scoped to one processor account
 * @param openBreakEffectsMinor the summed {@code ledger_effects} of the open breaks
 * @param processorEndingBalanceMinor MockPay's ending balance, or null without a settlement file
 * @param unmatchedPaidPayoutsMinor PAID payouts without a bank deposit, or null without a settlement file
 * @param bankClosingLedgerMinor the bank's closing ledger balance, or null without a bank statement
 */
public record LedgerFigures(
        List<UUID> unbalancedEntryIds,
        List<UUID> entriesWithBadLines,
        boolean appendOnlyTriggersPresent,
        long totalDebitsMinor,
        long totalCreditsMinor,
        List<UUID> paidOrdersWithoutSingleCapture,
        List<UUID> ordersRefundedBeyondCapture,
        Map<String, Long> accountBalancesMinor,
        Map<String, Long> openBreakEffectsMinor,
        Long processorEndingBalanceMinor,
        Long unmatchedPaidPayoutsMinor,
        Long bankClosingLedgerMinor,
        List<String> agedSuspenseRefs) {

    public LedgerFigures {
        unbalancedEntryIds = copy(unbalancedEntryIds);
        entriesWithBadLines = copy(entriesWithBadLines);
        paidOrdersWithoutSingleCapture = copy(paidOrdersWithoutSingleCapture);
        ordersRefundedBeyondCapture = copy(ordersRefundedBeyondCapture);
        accountBalancesMinor = accountBalancesMinor == null ? Map.of() : Map.copyOf(accountBalancesMinor);
        openBreakEffectsMinor = openBreakEffectsMinor == null ? Map.of() : Map.copyOf(openBreakEffectsMinor);
        agedSuspenseRefs = copy(agedSuspenseRefs);
    }

    private static <T> List<T> copy(List<T> list) {
        return list == null ? List.of() : List.copyOf(list);
    }

    /** The account's balance plus the open-break effects on it, with exact arithmetic. */
    long adjustedBalance(AccountCode account) {
        return Math.addExact(
                accountBalancesMinor.getOrDefault(account.code(), 0L),
                openBreakEffectsMinor.getOrDefault(account.code(), 0L));
    }
}
