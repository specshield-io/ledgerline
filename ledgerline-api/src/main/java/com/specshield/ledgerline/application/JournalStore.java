package com.specshield.ledgerline.application;

import com.specshield.ledgerline.domain.ledger.EntryType;
import com.specshield.ledgerline.domain.ledger.JournalEntry;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Port: the append-only journal (ADR 0007, D4). Writes join the caller's transaction. */
public interface JournalStore {

    /**
     * Stores the entry and its lines unless an entry with the same {@code (sourceType, sourceId)} exists.
     *
     * @return true if stored, false if the source was already posted (never throws for that duplicate)
     */
    boolean insertIfAbsent(JournalEntry entry, String createdBy, Instant createdAt);

    Optional<JournalEntry> findBySource(String sourceType, String sourceId);

    Optional<JournalEntry> findById(UUID entryId);

    List<JournalEntry> findByOrderId(UUID orderId);

    List<JournalEntry> findByPaymentId(String paymentId);

    List<JournalEntry> findByProcessorAccount(String processorAccountId);

    /** Whether an entry of this type names the payout, whatever its source. */
    boolean existsByPayout(String payoutId, EntryType type);
}
