package com.specshield.ledgerline.application;

import com.specshield.ledgerline.domain.ledger.JournalEntry;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Port: read-only questions about the journal, each answered by one SQL statement. */
public interface LedgerQueries {

    /** Entries with fewer than 2 lines or unequal debits and credits. */
    List<UUID> unbalancedEntryIds();

    /** Entries with a line that is not USD or not positive. */
    List<UUID> entriesWithBadLines();

    /** Whether the append-only triggers and the deferred balance trigger are installed and enabled. */
    boolean appendOnlyTriggersPresent();

    /** {@code [total debits, total credits]} over the whole journal, in cents. */
    long[] totalDebitsCredits();

    /**
     * Paid or refunded orders that do not have exactly one unreversed CAPTURE, or whose captured revenue (4000 credit)
     * differs from the order amount.
     */
    List<UUID> paidOrdersWithoutSingleCapture();

    /** Orders whose unreversed refunds exceed their unreversed captured revenue. */
    List<UUID> ordersRefundedBeyondCapture();

    /** Debit-positive balance per account code, for one processor account. Accounts without lines are absent. */
    Map<String, Long> accountBalances(String processorAccountId);

    /** Every account of the chart with its debits, credits and debit-positive balance, for one processor account. */
    List<TrialBalanceRow> trialBalance(String processorAccountId);

    /** Entries newest first, each filter optional (null), at most {@code limit}. */
    List<JournalEntry> entries(UUID orderId, String paymentId, String processorAccountId, int limit);

    /** One row of a trial balance. {@code balanceMinor} is debits minus credits. */
    record TrialBalanceRow(
            String accountCode,
            String name,
            String accountType,
            String normalSide,
            long debitsMinor,
            long creditsMinor,
            long balanceMinor) {}
}
