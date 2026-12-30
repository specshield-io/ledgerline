package com.specshield.ledgerline.domain.ledger;

import java.util.List;
import java.util.UUID;

/**
 * Evaluates the ledger invariants I1 to I10 (ADR 0007, D11) over a {@link LedgerFigures} snapshot. Pure: the same
 * figures always give the same results. I1 to I6 are global; I7 to I9 tie one processor account to an outside figure
 * and are NOT_APPLICABLE until that figure exists.
 */
public final class LedgerInvariants {

    private LedgerInvariants() {}

    public static List<InvariantResult> evaluate(LedgerFigures f) {
        return List.of(
                none(InvariantCode.ENTRY_BALANCED, f.unbalancedEntryIds(), "unbalanced entries"),
                none(
                        InvariantCode.USD_POSITIVE_LINES,
                        f.entriesWithBadLines(),
                        "entries with non-USD or non-positive lines"),
                appendOnly(f.appendOnlyTriggersPresent()),
                trialBalance(f.totalDebitsMinor(), f.totalCreditsMinor()),
                none(
                        InvariantCode.ONE_CAPTURE_PER_PAID_ORDER,
                        f.paidOrdersWithoutSingleCapture(),
                        "paid orders without exactly one matching capture"),
                none(
                        InvariantCode.REFUNDS_WITHIN_CAPTURE,
                        f.ordersRefundedBeyondCapture(),
                        "orders refunded beyond their capture"),
                ties(
                        InvariantCode.PROCESSOR_RECEIVABLE_TIES,
                        AccountCode.PROCESSOR_RECEIVABLE,
                        f,
                        f.processorEndingBalanceMinor(),
                        "MockPay ending balance",
                        "no settlement file yet"),
                ties(
                        InvariantCode.IN_TRANSIT_TIES,
                        AccountCode.CASH_IN_TRANSIT,
                        f,
                        f.unmatchedPaidPayoutsMinor(),
                        "PAID payouts not yet deposited",
                        "no settlement file yet"),
                ties(
                        InvariantCode.CASH_TIES_TO_BANK,
                        AccountCode.CASH_BANK,
                        f,
                        f.bankClosingLedgerMinor(),
                        "bank closing ledger balance",
                        "no bank statement yet"),
                agedSuspense(f.agedSuspenseRefs()));
    }

    /** PASS when the list of offenders is empty; expected 0, actual the number of offenders. */
    private static InvariantResult none(InvariantCode code, List<UUID> offenders, String what) {
        List<String> refs = offenders.stream().map(UUID::toString).toList();
        return refs.isEmpty()
                ? new InvariantResult(code, InvariantStatus.PASS, 0L, 0L, "no " + what, List.of())
                : new InvariantResult(
                        code, InvariantStatus.FAIL, 0L, (long) refs.size(), refs.size() + " " + what, refs);
    }

    private static InvariantResult appendOnly(boolean present) {
        return present
                ? new InvariantResult(
                        InvariantCode.APPEND_ONLY_ENFORCED,
                        InvariantStatus.PASS,
                        null,
                        null,
                        "append-only and balance triggers are installed",
                        List.of())
                : new InvariantResult(
                        InvariantCode.APPEND_ONLY_ENFORCED,
                        InvariantStatus.FAIL,
                        null,
                        null,
                        "a journal trigger is missing or disabled",
                        List.of());
    }

    /** Expected: debits; actual: credits. */
    private static InvariantResult trialBalance(long debits, long credits) {
        long difference = Math.subtractExact(debits, credits);
        return new InvariantResult(
                InvariantCode.TRIAL_BALANCE_ZERO,
                difference == 0 ? InvariantStatus.PASS : InvariantStatus.FAIL,
                debits,
                credits,
                "debits " + debits + ", credits " + credits + ", difference " + difference,
                List.of());
    }

    /** Expected: the outside figure; actual: the account balance plus open-break effects. */
    private static InvariantResult ties(
            InvariantCode code,
            AccountCode account,
            LedgerFigures f,
            Long outside,
            String outsideName,
            String notApplicableReason) {
        if (outside == null) {
            return new InvariantResult(
                    code, InvariantStatus.NOT_APPLICABLE, null, null, notApplicableReason, List.of());
        }
        long adjusted = f.adjustedBalance(account);
        long difference = Math.subtractExact(adjusted, outside);
        return new InvariantResult(
                code,
                difference == 0 ? InvariantStatus.PASS : InvariantStatus.FAIL,
                outside,
                adjusted,
                account.code() + " plus open-break effects is " + adjusted + ", " + outsideName + " is " + outside
                        + ", unexplained " + difference,
                List.of());
    }

    private static InvariantResult agedSuspense(List<String> refs) {
        return refs.isEmpty()
                ? new InvariantResult(
                        InvariantCode.SUSPENSE_NOT_AGED, InvariantStatus.PASS, 0L, 0L, "no aged suspense", List.of())
                : new InvariantResult(
                        InvariantCode.SUSPENSE_NOT_AGED,
                        InvariantStatus.FAIL,
                        0L,
                        (long) refs.size(),
                        refs.size() + " aged suspense items",
                        refs);
    }
}
