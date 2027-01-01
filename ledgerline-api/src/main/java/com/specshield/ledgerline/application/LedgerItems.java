package com.specshield.ledgerline.application;

import com.specshield.ledgerline.domain.ledger.AccountCode;
import com.specshield.ledgerline.domain.ledger.JournalEntry;
import com.specshield.ledgerline.domain.ledger.JournalLine;
import com.specshield.ledgerline.domain.ledger.Side;
import com.specshield.ledgerline.domain.recon.LedgerItem;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Journal entries as the matcher sees them: the CAPTURE, REFUND, DISPUTE and PAYOUT_REVERSAL entries nothing has
 * reversed, with signed gross, fee and net from the processor balance's point of view.
 */
final class LedgerItems {

    private LedgerItems() {}

    static List<LedgerItem> from(List<JournalEntry> entries) {
        Set<UUID> reversed = entries.stream()
                .map(JournalEntry::reversesEntryId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        List<LedgerItem> items = new ArrayList<>();
        for (JournalEntry e : entries) {
            if (reversed.contains(e.id())) {
                continue;
            }
            switch (e.type()) {
                case CAPTURE -> {
                    long gross = sum(e, AccountCode.SALES_REVENUE, Side.CREDIT);
                    long fee = sum(e, AccountCode.PROCESSOR_FEES, Side.DEBIT);
                    items.add(item(e, gross, fee));
                }
                case REFUND -> items.add(item(e, Math.negateExact(e.total().amountMinor()), 0));
                case DISPUTE -> {
                    long amount = sum(e, AccountCode.REFUNDS_AND_CHARGEBACKS, Side.DEBIT);
                    long fee = sum(e, AccountCode.DISPUTE_FEES, Side.DEBIT);
                    items.add(item(e, Math.negateExact(amount), fee));
                }
                case PAYOUT_REVERSAL -> items.add(item(e, e.total().amountMinor(), 0));
                default -> {
                    // Not part of L1: payouts, deposits, fees, suspense, openings, write-offs and reversals.
                }
            }
        }
        return items;
    }

    private static LedgerItem item(JournalEntry e, long gross, long fee) {
        return new LedgerItem(
                e.id(),
                e.type(),
                e.paymentId(),
                e.payoutId(),
                e.orderId(),
                gross,
                fee,
                Math.subtractExact(gross, fee),
                e.effectiveAt());
    }

    private static long sum(JournalEntry e, AccountCode account, Side side) {
        long total = 0;
        for (JournalLine line : e.lines()) {
            if (line.account() == account && line.side() == side) {
                total = Math.addExact(total, line.amount().amountMinor());
            }
        }
        return total;
    }
}
