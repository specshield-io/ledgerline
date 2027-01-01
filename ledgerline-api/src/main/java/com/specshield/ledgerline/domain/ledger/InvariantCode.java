package com.specshield.ledgerline.domain.ledger;

/** The ledger invariants I1 to I10 (ADR 0007, D11), in checklist order. */
public enum InvariantCode {
    ENTRY_BALANCED(
            "I1", "Every entry balances", "Each journal entry has at least 2 lines and its debits equal its credits."),
    USD_POSITIVE_LINES("I2", "Lines are positive USD", "Every journal line is in USD with an amount above zero."),
    APPEND_ONLY_ENFORCED(
            "I3",
            "The journal is append-only",
            "The database has the append-only triggers on both journal tables and the deferred balance trigger."),
    TRIAL_BALANCE_ZERO("I4", "Trial balance is zero", "Total debits equal total credits across all accounts."),
    ONE_CAPTURE_PER_PAID_ORDER(
            "I5",
            "One capture per paid order",
            "Each paid or refunded order has exactly one unreversed capture whose revenue equals the order amount."),
    REFUNDS_WITHIN_CAPTURE(
            "I6", "Refunds stay within the capture", "No order has more refunds booked than its captured revenue."),
    PROCESSOR_RECEIVABLE_TIES(
            "I7",
            "Processor receivable ties to MockPay",
            "Balance of 1100 plus open-break effects on 1100 equals MockPay's ending balance."),
    IN_TRANSIT_TIES(
            "I8",
            "Cash in transit ties to open payouts",
            "Balance of 1010 plus open-break effects on 1010 equals the PAID payouts not yet deposited at the bank."),
    CASH_TIES_TO_BANK(
            "I9",
            "Cash ties to the bank",
            "Balance of 1000 plus open-break effects on 1000 equals the bank statement's closing ledger balance."),
    SUSPENSE_NOT_AGED("I10", "Suspense is not aged", "No amount sits in 1900 Suspense beyond its SLA.");

    private final String id;
    private final String title;
    private final String howChecked;

    InvariantCode(String id, String title, String howChecked) {
        this.id = id;
        this.title = title;
        this.howChecked = howChecked;
    }

    /** The short id, I1 to I10. */
    public String id() {
        return id;
    }

    public String title() {
        return title;
    }

    public String howChecked() {
        return howChecked;
    }
}
