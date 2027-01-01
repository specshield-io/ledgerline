package com.specshield.ledgerline.domain.ledger;

import com.specshield.ledgerline.domain.Money;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * A balanced journal entry (ADR 0007, D4). It is immutable: a correction is a new {@link EntryType#REVERSAL} entry,
 * never an edit. {@code orderId}, {@code paymentId}, {@code payoutId} and {@code reversesEntryId} are optional; every
 * other field is required.
 *
 * <p>The database checks the same balance rule again at commit (trigger {@code journal_lines_balanced}).
 */
public record JournalEntry(
        UUID id,
        EntryType type,
        String sourceType,
        String sourceId,
        String processorAccountId,
        UUID orderId,
        String paymentId,
        String payoutId,
        UUID reversesEntryId,
        String description,
        Instant effectiveAt,
        List<JournalLine> lines) {

    public JournalEntry {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(sourceType, "sourceType");
        Objects.requireNonNull(sourceId, "sourceId");
        Objects.requireNonNull(processorAccountId, "processorAccountId");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(effectiveAt, "effectiveAt");
        Objects.requireNonNull(lines, "lines");
        lines = List.copyOf(lines);
        if (lines.size() < 2) {
            throw new UnbalancedEntryException("journal entry " + id + " needs at least 2 lines, has " + lines.size());
        }
        String currency = lines.getFirst().amount().currency();
        long debits = 0;
        long credits = 0;
        for (JournalLine line : lines) {
            if (!currency.equals(line.amount().currency())) {
                throw new UnbalancedEntryException("journal entry " + id + " mixes currencies");
            }
            if (line.side() == Side.DEBIT) {
                debits = Math.addExact(debits, line.amount().amountMinor());
            } else {
                credits = Math.addExact(credits, line.amount().amountMinor());
            }
        }
        if (debits != credits) {
            throw new UnbalancedEntryException(
                    "journal entry " + id + " is unbalanced: debits " + debits + " != credits " + credits);
        }
        effectiveAt = effectiveAt.truncatedTo(ChronoUnit.MICROS);
    }

    /** The sum of the debit lines, which equals the sum of the credit lines. */
    public Money total() {
        return lines.stream()
                .filter(line -> line.side() == Side.DEBIT)
                .map(JournalLine::amount)
                .reduce(Money.zero(), Money::plus);
    }
}
