package com.specshield.ledgerline.domain.recon;

/**
 * The deterministic reconciliation scenarios (ADR 0007, D12). Each one is the same synthetic business day of 40 orders
 * with one kind of problem added; {@code bad-day} has all of them at once.
 */
public enum ReconScenario {
    CLEAN_DAY(
            "clean-day",
            "Clean day",
            "40 orders captured, one partial refund, one payout deposited at the bank.",
            "No breaks; the two orders captured after MockPay's cutoff are reconciling items, not breaks."),
    MISSED_REFUND(
            "missed-refund",
            "Missed refund",
            "MockPay refunded 20.00 on an order the ledger never refunded.",
            "REFUND_NOT_BOOKED; its effect on 1100 explains the whole processor difference."),
    FEE_DRIFT(
            "fee-drift",
            "Fee drift",
            "MockPay charged 310 bps instead of 290 on three orders.",
            "Three FEE_MISMATCH breaks owned by accounting."),
    UNBOOKED_DISPUTE(
            "unbooked-dispute",
            "Unbooked dispute",
            "A chargeback and its dispute fee were settled by MockPay but never booked.",
            "DISPUTE_NOT_BOOKED, routed to risk."),
    AMOUNT_MISMATCH(
            "amount-mismatch",
            "Amount mismatch",
            "MockPay settled one order for 4.99 less than the ledger captured.",
            "AMOUNT_MISMATCH with expected and actual net."),
    MISSING_ITEMS(
            "missing-items",
            "Missing items",
            "MockPay settled a charge the ledger never saw, and missed one the ledger captured.",
            "MISSING_IN_LEDGER and MISSING_AT_PROCESSOR, with opposite effects on 1100."),
    DUPLICATE_SETTLEMENT_LINE(
            "duplicate-settlement-line",
            "Duplicate settlement line",
            "The settlement file repeats one balance transaction.",
            "DUPLICATE_SETTLEMENT_LINE, and the payout no longer nets to its delivered lines."),
    HOLIDAY_IN_TRANSIT(
            "holiday-in-transit",
            "Holiday in transit",
            "A late payout falls on the holiday and reaches the bank on the next business day.",
            "PAYOUT_IN_TRANSIT, then AUTO_CLEARED after advancing a bank day."),
    PAYOUT_FAILED(
            "payout-failed",
            "Payout failed",
            "A payout booked from its notification was reversed by MockPay and never reached the bank.",
            "PAYOUT_REVERSAL_NOT_BOOKED at SEV1."),
    UNEXPECTED_BANK_ITEMS(
            "unexpected-bank-items",
            "Unexpected bank items",
            "The bank shows a customer ACH credit and a monthly service fee.",
            "UNEXPECTED_BANK_CREDIT (booked to suspense) and UNEXPECTED_BANK_DEBIT."),
    AMBIGUOUS_PAYOUT(
            "ambiguous-payout",
            "Ambiguous payout",
            "Two payouts of the same amount arrive as two unreferenced MOCKPAY credits.",
            "Two AMBIGUOUS_MATCH breaks with two candidates each; the engine never picks one."),
    BANK_FILE_RESEND(
            "bank-file-resend",
            "Bank file resend",
            "The bank sends the same file twice, then a corrected one.",
            "The resend is ignored as a duplicate; the correction supersedes the statement."),
    BAD_DAY(
            "bad-day",
            "Bad day",
            "Every problem above at once, except the clean day and the file resend.",
            "Sixteen breaks, one of them in transit, and every unexplained difference still zero.");

    private final String slug;
    private final String title;
    private final String description;
    private final String watchFor;

    ReconScenario(String slug, String title, String description, String watchFor) {
        this.slug = slug;
        this.title = title;
        this.description = description;
        this.watchFor = watchFor;
    }

    public String slug() {
        return slug;
    }

    public String title() {
        return title;
    }

    public String description() {
        return description;
    }

    public String watchFor() {
        return watchFor;
    }

    /** @throws UnknownReconScenarioException for any other slug */
    public static ReconScenario fromSlug(String slug) {
        for (ReconScenario s : values()) {
            if (s.slug.equals(slug)) {
                return s;
            }
        }
        throw new UnknownReconScenarioException(slug);
    }
}
