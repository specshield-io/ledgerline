package com.specshield.ledgerline.application;

import static com.specshield.ledgerline.domain.ledger.JournalLine.credit;
import static com.specshield.ledgerline.domain.ledger.JournalLine.debit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.specshield.ledgerline.domain.Money;
import com.specshield.ledgerline.domain.Order;
import com.specshield.ledgerline.domain.OrderIds;
import com.specshield.ledgerline.domain.OrderStatus;
import com.specshield.ledgerline.domain.PaymentEvent;
import com.specshield.ledgerline.domain.PaymentEventType;
import com.specshield.ledgerline.domain.ledger.AccountCode;
import com.specshield.ledgerline.domain.ledger.EntrySource;
import com.specshield.ledgerline.domain.ledger.EntryType;
import com.specshield.ledgerline.domain.ledger.FeeSchedule;
import com.specshield.ledgerline.domain.ledger.JournalEntry;
import com.specshield.ledgerline.domain.ledger.PostingRules;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class LedgerServiceTest {

    static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");
    static final Instant OCCURRED = Instant.parse("2026-12-24T11:59:58Z");
    static final UUID ORDER_ID = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-7c8d9e0f1a2b");
    static final String ACCT = "mp_acct_live";

    final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    final InMemory.Journal journal = new InMemory.Journal();
    final LedgerService service = new LedgerService(
            journal,
            new LedgerProperties(ACCT, 290, 30),
            FeeSchedule.DEFAULT,
            new OrderIds(clock, new SplittableRandom(7)),
            clock);

    static Order order(OrderStatus status) {
        return InMemory.order(ORDER_ID, status, NOW);
    }

    static PaymentEvent event(String id, PaymentEventType type) {
        return new PaymentEvent(id, type, ORDER_ID, 2599, OCCURRED, 2);
    }

    @ParameterizedTest(name = "{0} -> PAID")
    @CsvSource({"PAYMENT_PENDING", "PAYMENT_FAILED"})
    @DisplayName("an order that becomes PAID from a non-paid state books one capture with the scheduled fee")
    void capture(OrderStatus from) {
        Optional<LedgerService.PostingResult> result = service.postForTransition(
                order(from), order(OrderStatus.PAID), event("evt_paid", PaymentEventType.PAYMENT_SUCCEEDED), "mp_1");

        assertThat(result).hasValueSatisfying(r -> assertThat(r.created()).isTrue());
        InMemory.Journal.Stored stored = journal.rows.getFirst();
        JournalEntry entry = stored.entry();
        assertThat(journal.rows).hasSize(1);
        assertThat(entry.id()).isEqualTo(result.get().entryId());
        assertThat(entry.type()).isEqualTo(EntryType.CAPTURE);
        assertThat(entry.sourceType()).isEqualTo("PAYMENT_EVENT");
        assertThat(entry.sourceId()).isEqualTo("evt_paid");
        assertThat(entry.processorAccountId()).isEqualTo(ACCT);
        assertThat(entry.orderId()).isEqualTo(ORDER_ID);
        assertThat(entry.paymentId()).isEqualTo("mp_1");
        assertThat(entry.effectiveAt()).isEqualTo(OCCURRED);
        assertThat(entry.lines())
                .containsExactly(
                        debit(AccountCode.PROCESSOR_RECEIVABLE, Money.usd(2494)),
                        debit(AccountCode.PROCESSOR_FEES, Money.usd(105)),
                        credit(AccountCode.SALES_REVENUE, Money.usd(2599)));
        assertThat(stored.createdBy()).isEqualTo("provider:mockpay");
        assertThat(stored.createdAt()).isEqualTo(NOW);
    }

    @Test
    @DisplayName("a partial refund books the refunded amount; a later full refund books only the rest")
    void refunds() {
        Optional<LedgerService.PostingResult> partial = service.postForTransition(
                order(OrderStatus.PAID),
                order(OrderStatus.PARTIALLY_REFUNDED),
                event("evt_r1", PaymentEventType.REFUND_SUCCEEDED),
                null);
        assertThat(partial).hasValueSatisfying(r -> {
            assertThat(r.created()).isTrue();
            assertThat(r.entryId()).isEqualTo(journal.entries().getFirst().id());
        });
        service.postForTransition(
                order(OrderStatus.PARTIALLY_REFUNDED),
                order(OrderStatus.REFUNDED),
                event("evt_r2", PaymentEventType.REFUND_SUCCEEDED),
                null);

        assertThat(journal.entries())
                .extracting(JournalEntry::type)
                .containsExactly(EntryType.REFUND, EntryType.REFUND);
        assertThat(journal.entries().get(0).lines())
                .containsExactly(
                        debit(AccountCode.REFUNDS_AND_CHARGEBACKS, Money.usd(1000)),
                        credit(AccountCode.PROCESSOR_RECEIVABLE, Money.usd(1000)));
        assertThat(journal.entries().get(1).total()).isEqualTo(Money.usd(1599));
        assertThat(journal.entries().get(1).sourceId()).isEqualTo("evt_r2");
        assertThat(journal.entries().get(1).paymentId()).isNull();
    }

    @Test
    @DisplayName("a full refund of a paid order books a refund and no second capture")
    void fullRefundIsNotACapture() {
        service.postForTransition(
                order(OrderStatus.PAID),
                order(OrderStatus.REFUNDED),
                event("evt_r", PaymentEventType.REFUND_SUCCEEDED),
                null);

        assertThat(journal.entries()).singleElement().satisfies(e -> {
            assertThat(e.type()).isEqualTo(EntryType.REFUND);
            assertThat(e.total()).isEqualTo(Money.usd(2599));
        });
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({
        "CREATED, PAYMENT_PENDING",
        "PAYMENT_PENDING, PAYMENT_FAILED",
        "CREATED, CANCELLED",
        "PAYMENT_FAILED, PAYMENT_PENDING",
        "PAID, PAID",
        "PARTIALLY_REFUNDED, PARTIALLY_REFUNDED"
    })
    @DisplayName("transitions that move no money post nothing")
    void noMoneyMovement(OrderStatus from, OrderStatus to) {
        assertThat(service.postForTransition(
                        order(from), order(to), event("evt_x", PaymentEventType.PAYMENT_INITIATED), null))
                .isEmpty();
        assertThat(journal.rows).isEmpty();
    }

    @Test
    @DisplayName("replaying the same provider event posts once and returns the stored entry id")
    void idempotentReplay() {
        PaymentEvent paid = event("evt_paid", PaymentEventType.PAYMENT_SUCCEEDED);
        LedgerService.PostingResult first = service.postForTransition(
                        order(OrderStatus.PAYMENT_PENDING), order(OrderStatus.PAID), paid, "mp_1")
                .orElseThrow();
        LedgerService.PostingResult again = service.postForTransition(
                        order(OrderStatus.PAYMENT_PENDING), order(OrderStatus.PAID), paid, "mp_1")
                .orElseThrow();

        assertThat(first.created()).isTrue();
        assertThat(again.created()).isFalse();
        assertThat(again.entryId()).isEqualTo(first.entryId());
        assertThat(journal.rows).hasSize(1);
    }

    @Test
    @DisplayName("post stores a new entry, reports a repeat, and fails loudly if the store loses the entry")
    void post() {
        JournalEntry entry = PostingRules.openingBalance(
                new EntrySource(service.newEntryId(), "OPENING_BALANCE", "ob-1", ACCT, NOW), Money.usd(500));
        assertThat(service.post(entry, "recon")).isEqualTo(new LedgerService.PostingResult(true, entry.id()));
        assertThat(service.post(entry, "recon")).isEqualTo(new LedgerService.PostingResult(false, entry.id()));
        assertThat(journal.rows)
                .singleElement()
                .satisfies(r -> assertThat(r.createdBy()).isEqualTo("recon"));

        LedgerService broken = new LedgerService(
                new InMemory.Journal() {
                    @Override
                    public boolean insertIfAbsent(JournalEntry e, String createdBy, Instant createdAt) {
                        return false;
                    }
                },
                new LedgerProperties(ACCT, 290, 30),
                FeeSchedule.DEFAULT,
                new OrderIds(clock, new SplittableRandom(7)),
                clock);
        assertThatThrownBy(() -> broken.post(entry, "recon"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("OPENING_BALANCE/ob-1");
    }

    @Test
    @DisplayName("the service exposes its processor account, fee schedule and fresh entry ids")
    void accessors() {
        assertThat(service.processorAccountId()).isEqualTo(ACCT);
        assertThat(service.feeSchedule()).isEqualTo(FeeSchedule.DEFAULT);
        assertThat(List.of(service.newEntryId(), service.newEntryId())).doesNotHaveDuplicates();
    }
}
