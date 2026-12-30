package com.specshield.ledgerline.application;

import com.specshield.ledgerline.domain.Order;
import com.specshield.ledgerline.domain.OrderIds;
import com.specshield.ledgerline.domain.OrderStatus;
import com.specshield.ledgerline.domain.PaymentEvent;
import com.specshield.ledgerline.domain.ledger.EntrySource;
import com.specshield.ledgerline.domain.ledger.FeeSchedule;
import com.specshield.ledgerline.domain.ledger.JournalEntry;
import com.specshield.ledgerline.domain.ledger.PostingRules;
import java.time.Clock;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Posts journal entries (ADR 0007, D1). Webhook postings run inside the payment event transaction, so an order change
 * and its entry commit or roll back together. Posting is idempotent on {@code (source_type, source_id)}.
 */
@Service
public class LedgerService {

    public static final String SOURCE_PAYMENT_EVENT = "PAYMENT_EVENT";
    public static final String SOURCE_DEMO_SEED = "DEMO_SEED";
    static final String PROVIDER_ACTOR = "provider:mockpay";

    private static final Set<OrderStatus> PAID_STATES =
            Set.of(OrderStatus.PAID, OrderStatus.PARTIALLY_REFUNDED, OrderStatus.REFUNDED);

    /** Whether the entry was stored now, or its source had been posted before. */
    public record PostingResult(boolean created, UUID entryId) {}

    private final JournalStore journal;
    private final LedgerProperties properties;
    private final FeeSchedule fees;
    private final OrderIds ids;
    private final Clock clock;

    public LedgerService(
            JournalStore journal, LedgerProperties properties, FeeSchedule fees, OrderIds ids, Clock clock) {
        this.journal = journal;
        this.properties = properties;
        this.fees = fees;
        this.ids = ids;
        this.clock = clock;
    }

    /** The processor account that live postings belong to. */
    public String processorAccountId() {
        return properties.processorAccountId();
    }

    /** The fee schedule captures are booked with. */
    public FeeSchedule feeSchedule() {
        return fees;
    }

    /** A new entry id (time ordered, like order ids). */
    public UUID newEntryId() {
        return ids.next();
    }

    /**
     * Stores {@code entry} unless its source was posted before. On a repeat, the result carries the id of the entry
     * already stored.
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public PostingResult post(JournalEntry entry, String createdBy) {
        if (journal.insertIfAbsent(entry, createdBy, clock.instant())) {
            return new PostingResult(true, entry.id());
        }
        UUID existing = journal.findBySource(entry.sourceType(), entry.sourceId())
                .map(JournalEntry::id)
                .orElseThrow(() -> new IllegalStateException(
                        "entry for " + entry.sourceType() + "/" + entry.sourceId() + " was neither stored nor found"));
        return new PostingResult(false, existing);
    }

    /**
     * Books what an applied provider event means for the books: a capture when the order became PAID from a non-paid
     * state, a refund when the refunded amount grew. Any other transition posts nothing.
     *
     * @param paymentId MockPay's payment id from the event payload, or null if the payload has none
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<PostingResult> postForTransition(Order before, Order after, PaymentEvent event, String paymentId) {
        EntrySource source = new EntrySource(
                newEntryId(),
                SOURCE_PAYMENT_EVENT,
                event.providerEventId(),
                properties.processorAccountId(),
                event.occurredAt());
        if (after.status() == OrderStatus.PAID && !PAID_STATES.contains(before.status())) {
            return Optional.of(
                    post(PostingRules.capture(source, after.id(), paymentId, after.amount(), fees), PROVIDER_ACTOR));
        }
        if (after.refundedMinor() > before.refundedMinor()) {
            return Optional.of(post(
                    PostingRules.refund(
                            source, after.id(), paymentId, after.refunded().minus(before.refunded())),
                    PROVIDER_ACTOR));
        }
        return Optional.empty();
    }
}
