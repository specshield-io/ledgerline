package com.specshield.ledgerline.domain.ledger;

import static com.specshield.ledgerline.domain.ledger.AccountCode.CASH_BANK;
import static com.specshield.ledgerline.domain.ledger.AccountCode.CASH_IN_TRANSIT;
import static com.specshield.ledgerline.domain.ledger.AccountCode.DISPUTE_FEES;
import static com.specshield.ledgerline.domain.ledger.AccountCode.OPENING_BALANCE_EQUITY;
import static com.specshield.ledgerline.domain.ledger.AccountCode.PROCESSOR_FEES;
import static com.specshield.ledgerline.domain.ledger.AccountCode.PROCESSOR_RECEIVABLE;
import static com.specshield.ledgerline.domain.ledger.AccountCode.RECON_WRITE_OFFS;
import static com.specshield.ledgerline.domain.ledger.AccountCode.REFUNDS_AND_CHARGEBACKS;
import static com.specshield.ledgerline.domain.ledger.AccountCode.SALES_REVENUE;
import static com.specshield.ledgerline.domain.ledger.AccountCode.SUSPENSE;
import static com.specshield.ledgerline.domain.ledger.JournalLine.credit;
import static com.specshield.ledgerline.domain.ledger.JournalLine.debit;

import com.specshield.ledgerline.domain.Money;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** The posting rules of ADR 0007, D3: one factory per entry type, each returning a balanced {@link JournalEntry}. */
public final class PostingRules {

    private PostingRules() {}

    /**
     * Dr 1100 (gross - fee), Dr 6000 fee, Cr 4000 gross. A zero fee books no 6000 line.
     *
     * @throws UnbalancedEntryException if the fee is not smaller than the gross amount: the receivable line would be
     *     zero or negative
     */
    public static JournalEntry capture(EntrySource source, UUID orderId, String paymentId, Money gross, Money fee) {
        if (!gross.isGreaterThan(fee)) {
            throw new UnbalancedEntryException(
                    "capture fee " + fee.amountMinor() + " must be smaller than gross " + gross.amountMinor());
        }
        List<JournalLine> lines = new ArrayList<>();
        lines.add(debit(PROCESSOR_RECEIVABLE, gross.minus(fee)));
        if (!fee.isZero()) {
            lines.add(debit(PROCESSOR_FEES, fee));
        }
        lines.add(credit(SALES_REVENUE, gross));
        return entry(source, EntryType.CAPTURE, orderId, paymentId, null, "Capture of payment " + paymentId, lines);
    }

    /** {@link #capture(EntrySource, UUID, String, Money, Money)} with the fee taken from {@code schedule}. */
    public static JournalEntry capture(
            EntrySource source, UUID orderId, String paymentId, Money gross, FeeSchedule schedule) {
        return capture(source, orderId, paymentId, gross, schedule.feeFor(gross));
    }

    /** Dr 4900 / Cr 1100. MockPay returns no fee on a refund. */
    public static JournalEntry refund(EntrySource source, UUID orderId, String paymentId, Money amount) {
        return entry(
                source,
                EntryType.REFUND,
                orderId,
                paymentId,
                null,
                "Refund of payment " + paymentId,
                List.of(debit(REFUNDS_AND_CHARGEBACKS, amount), credit(PROCESSOR_RECEIVABLE, amount)));
    }

    /** Dr 4900 amount, Dr 6010 dispute fee / Cr 1100 (amount + fee). A zero fee books no 6010 line. */
    public static JournalEntry dispute(
            EntrySource source, UUID orderId, String paymentId, Money amount, Money disputeFee) {
        List<JournalLine> lines = new ArrayList<>();
        lines.add(debit(REFUNDS_AND_CHARGEBACKS, amount));
        if (!disputeFee.isZero()) {
            lines.add(debit(DISPUTE_FEES, disputeFee));
        }
        lines.add(credit(PROCESSOR_RECEIVABLE, amount.plus(disputeFee)));
        return entry(source, EntryType.DISPUTE, orderId, paymentId, null, "Dispute on payment " + paymentId, lines);
    }

    /**
     * A positive delta means MockPay charged more than the expected fee: Dr 6000 / Cr 1100. A negative delta is the
     * mirror: Dr 1100 / Cr 6000.
     *
     * @throws IllegalArgumentException if the delta is zero
     */
    public static JournalEntry feeAdjustment(
            EntrySource source, UUID orderId, String paymentId, long signedDeltaMinor) {
        Money amount = Money.usd(magnitude(signedDeltaMinor, "fee adjustment"));
        List<JournalLine> lines = signedDeltaMinor > 0
                ? List.of(debit(PROCESSOR_FEES, amount), credit(PROCESSOR_RECEIVABLE, amount))
                : List.of(debit(PROCESSOR_RECEIVABLE, amount), credit(PROCESSOR_FEES, amount));
        return entry(
                source,
                EntryType.FEE_ADJUSTMENT,
                orderId,
                paymentId,
                null,
                "Fee adjustment on payment " + paymentId,
                lines);
    }

    /** Dr 1010 / Cr 1100: the processor has sent a payout towards the bank. */
    public static JournalEntry payout(EntrySource source, String payoutId, Money amount) {
        return entry(
                source,
                EntryType.PAYOUT,
                null,
                null,
                payoutId,
                "Payout " + payoutId,
                List.of(debit(CASH_IN_TRANSIT, amount), credit(PROCESSOR_RECEIVABLE, amount)));
    }

    /** Dr 1100 / Cr 1010: a payout failed and the money is back at the processor. */
    public static JournalEntry payoutReversal(EntrySource source, String payoutId, Money amount) {
        return entry(
                source,
                EntryType.PAYOUT_REVERSAL,
                null,
                null,
                payoutId,
                "Reversal of failed payout " + payoutId,
                List.of(debit(PROCESSOR_RECEIVABLE, amount), credit(CASH_IN_TRANSIT, amount)));
    }

    /** Dr 1000 / Cr 1010: the payout arrived at the bank. */
    public static JournalEntry bankDeposit(EntrySource source, String payoutId, Money amount) {
        return entry(
                source,
                EntryType.BANK_DEPOSIT,
                null,
                null,
                payoutId,
                "Bank deposit of payout " + payoutId,
                List.of(debit(CASH_BANK, amount), credit(CASH_IN_TRANSIT, amount)));
    }

    /** Dr 6020 / Cr 1000. */
    public static JournalEntry bankFee(EntrySource source, Money amount) {
        return entry(
                source,
                EntryType.BANK_FEE,
                null,
                null,
                null,
                "Bank fee",
                List.of(debit(AccountCode.BANK_FEES, amount), credit(CASH_BANK, amount)));
    }

    /** Dr 1000 / Cr 1900: money arrived that nothing explains yet. */
    public static JournalEntry unidentifiedReceipt(EntrySource source, Money amount) {
        return entry(
                source,
                EntryType.UNIDENTIFIED_RECEIPT,
                null,
                null,
                null,
                "Unidentified bank receipt",
                List.of(debit(CASH_BANK, amount), credit(SUSPENSE, amount)));
    }

    /**
     * Writes off a difference against {@code account}. A positive effect means the account must be debited: Dr account
     * / Cr 6900. A negative effect is Dr 6900 / Cr account.
     *
     * @throws IllegalArgumentException if the effect is zero or the account is 6900 itself
     */
    public static JournalEntry writeOff(EntrySource source, AccountCode account, long signedEffectMinor) {
        Objects.requireNonNull(account, "account");
        if (account == RECON_WRITE_OFFS) {
            throw new IllegalArgumentException("cannot write off against the write-off account itself");
        }
        Money amount = Money.usd(magnitude(signedEffectMinor, "write-off"));
        List<JournalLine> lines = signedEffectMinor > 0
                ? List.of(debit(account, amount), credit(RECON_WRITE_OFFS, amount))
                : List.of(debit(RECON_WRITE_OFFS, amount), credit(account, amount));
        return entry(
                source, EntryType.WRITE_OFF, null, null, null, "Write-off against account " + account.code(), lines);
    }

    /** Dr 1000 / Cr 3000. */
    public static JournalEntry openingBalance(EntrySource source, Money amount) {
        return entry(
                source,
                EntryType.OPENING_BALANCE,
                null,
                null,
                null,
                "Opening balance",
                List.of(debit(CASH_BANK, amount), credit(OPENING_BALANCE_EQUITY, amount)));
    }

    /**
     * A new entry that books every line of {@code original} on the opposite side, with source REVERSAL / the original
     * id. Because {@code (source_type, source_id)} is unique, an entry can be reversed only once.
     */
    public static JournalEntry reversal(JournalEntry original, UUID newId, Instant at) {
        return new JournalEntry(
                newId,
                EntryType.REVERSAL,
                EntryType.REVERSAL.name(),
                original.id().toString(),
                original.processorAccountId(),
                original.orderId(),
                original.paymentId(),
                original.payoutId(),
                original.id(),
                "Reversal of entry " + original.id(),
                at,
                original.lines().stream().map(JournalLine::mirrored).toList());
    }

    private static JournalEntry entry(
            EntrySource source,
            EntryType type,
            UUID orderId,
            String paymentId,
            String payoutId,
            String description,
            List<JournalLine> lines) {
        return new JournalEntry(
                source.entryId(),
                type,
                source.sourceType(),
                source.sourceId(),
                source.processorAccountId(),
                orderId,
                paymentId,
                payoutId,
                null,
                description,
                source.effectiveAt(),
                lines);
    }

    private static long magnitude(long signedMinor, String what) {
        if (signedMinor == 0) {
            throw new IllegalArgumentException(what + " must not be zero");
        }
        return Math.absExact(signedMinor);
    }
}
