package com.specshield.ledgerline.domain.ledger;

import java.time.Instant;
import java.util.UUID;

/**
 * What every posting needs, whatever its type: the new entry's id, where it came from ({@code sourceType},
 * {@code sourceId}: unique together in {@code journal_entries}), the processor account and when it takes effect.
 * Null checks happen in {@link JournalEntry}.
 */
public record EntrySource(
        UUID entryId, String sourceType, String sourceId, String processorAccountId, Instant effectiveAt) {}
