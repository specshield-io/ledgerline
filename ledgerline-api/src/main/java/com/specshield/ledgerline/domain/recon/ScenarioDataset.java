package com.specshield.ledgerline.domain.recon;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/** Everything one scenario seeds and generates for its processor account. */
public record ScenarioDataset(
        String processorAccountId,
        LocalDate businessDate,
        long processorStartingBalanceMinor,
        List<OrderSeed> orders,
        List<LedgerSeed> ledger,
        List<ProcessorActivity> activity,
        List<PayoutPlan> payouts,
        Set<String> duplicateBalanceTransactionIds,
        List<BankDay> bankDays) {

    public ScenarioDataset {
        orders = List.copyOf(orders);
        ledger = List.copyOf(ledger);
        activity = List.copyOf(activity);
        payouts = List.copyOf(payouts);
        duplicateBalanceTransactionIds = Set.copyOf(duplicateBalanceTransactionIds);
        bankDays = List.copyOf(bankDays);
    }
}
