package com.specshield.ledgerline.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.specshield.ledgerline.ReconSamples;
import com.specshield.ledgerline.domain.Order;
import com.specshield.ledgerline.domain.OrderIds;
import com.specshield.ledgerline.domain.OrderStatus;
import com.specshield.ledgerline.domain.ledger.EntryType;
import com.specshield.ledgerline.domain.ledger.FeeSchedule;
import com.specshield.ledgerline.domain.ledger.JournalEntry;
import com.specshield.ledgerline.domain.recon.LedgerSeed;
import com.specshield.ledgerline.domain.recon.OrderSeed;
import com.specshield.ledgerline.domain.recon.ReconScenario;
import com.specshield.ledgerline.domain.recon.ScenarioDataset;
import com.specshield.ledgerline.domain.recon.ScenarioDatasets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.SplittableRandom;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class ReconDatasetSeederTest {

    static final String ACCT = "mp_acct_0a1b2c3d";

    final Clock clock = Clock.fixed(Instant.parse("2027-01-01T00:00:00Z"), ZoneOffset.UTC);
    final InMemory.Orders orders = new InMemory.Orders();
    final InMemory.Journal journal = new InMemory.Journal();
    final ProviderLedger provider = mock(ProviderLedger.class);
    final LedgerService ledger = new LedgerService(
            journal,
            new LedgerProperties("mp_acct_live", 290, 30),
            FeeSchedule.DEFAULT,
            new OrderIds(clock, new SplittableRandom(1)),
            clock);
    final ReconDatasetSeeder seeder = new ReconDatasetSeeder(orders, provider, ledger);

    static ScenarioDataset dataset(ReconScenario s) {
        return ScenarioDatasets.build(
                s,
                ACCT,
                ReconSamples.DAY,
                FeeSchedule.DEFAULT,
                1500,
                1_500_000,
                "000123456789",
                ReconSamples.calendar());
    }

    @Test
    @DisplayName("orders, MockPay's payments and the journal are seeded, the journal as recon:<slug>")
    void seed() {
        ScenarioDataset ds = dataset(ReconScenario.PAYOUT_FAILED);

        seeder.seed(ds, "payout-failed");

        assertThat(orders.rows).hasSize(40);
        OrderSeed first = ds.orders().getFirst();
        Order order = orders.rows.get(first.orderId());
        assertThat(order.merchantRef()).isEqualTo(first.merchantRef());
        assertThat(order.amountMinor()).isEqualTo(first.amountMinor());
        assertThat(order.status()).isEqualTo(OrderStatus.PARTIALLY_REFUNDED);
        assertThat(order.refundedMinor()).isEqualTo(2000);
        assertThat(order.lastEventSequence()).isEqualTo(3);
        assertThat(order.createdAt()).isEqualTo(first.capturedAt().minusSeconds(120));
        assertThat(order.updatedAt()).isEqualTo(first.capturedAt());
        assertThat(orders.rows.get(ds.orders().get(1).orderId()).lastEventSequence())
                .isEqualTo(2);

        InOrder sequence = inOrder(provider);
        sequence.verify(provider)
                .record(
                        first.paymentId(),
                        first.orderId(),
                        first.amountMinor(),
                        "USD",
                        3,
                        first.capturedAt().minusSeconds(120));
        sequence.verify(provider).settleSucceeded(first.paymentId(), first.capturedAt());

        assertThat(journal.rows).hasSize(ds.ledger().size());
        assertThat(journal.rows).allSatisfy(r -> assertThat(r.createdBy()).isEqualTo("recon:payout-failed"));
        List<JournalEntry> entries = journal.entries();
        JournalEntry opening = entries.getFirst();
        assertThat(opening.type()).isEqualTo(EntryType.OPENING_BALANCE);
        assertThat(opening.sourceType()).isEqualTo("OPENING_BALANCE");
        assertThat(opening.sourceId()).isEqualTo(ACCT);
        assertThat(opening.processorAccountId()).isEqualTo(ACCT);
        assertThat(opening.total().amountMinor()).isEqualTo(1_500_000);
        JournalEntry capture = entries.get(1);
        assertThat(capture.type()).isEqualTo(EntryType.CAPTURE);
        assertThat(capture.sourceType()).isEqualTo("RECON_SEED");
        assertThat(capture.sourceId()).isEqualTo(ACCT + ":capture:1");
        assertThat(capture.orderId()).isEqualTo(first.orderId());
        assertThat(capture.paymentId()).isEqualTo(first.paymentId());
        assertThat(capture.effectiveAt()).isEqualTo(first.capturedAt());
        assertThat(entries.stream().filter(e -> e.type() == EntryType.REFUND))
                .singleElement()
                .satisfies(e -> {
                    assertThat(e.sourceId()).isEqualTo(ACCT + ":refund:1");
                    assertThat(e.total().amountMinor()).isEqualTo(2000);
                    assertThat(e.paymentId()).isEqualTo(first.paymentId());
                });
        LedgerSeed payoutSeed = ds.ledger().stream()
                .filter(l -> l.type() == EntryType.PAYOUT)
                .findFirst()
                .orElseThrow();
        assertThat(entries.stream().filter(e -> e.type() == EntryType.PAYOUT))
                .singleElement()
                .satisfies(e -> {
                    assertThat(e.sourceType()).isEqualTo("PAYOUT_NOTIFICATION");
                    assertThat(e.sourceId()).isEqualTo(payoutSeed.payoutId());
                    assertThat(e.payoutId()).isEqualTo(payoutSeed.payoutId());
                    assertThat(e.total().amountMinor()).isEqualTo(payoutSeed.amountMinor());
                    assertThat(e.effectiveAt()).isEqualTo(payoutSeed.effectiveAt());
                });
        verify(provider)
                .settleSucceeded(
                        ds.orders().getLast().paymentId(), ds.orders().getLast().capturedAt());
    }

    @Test
    @DisplayName("a seed of an entry type scenarios do not book is rejected")
    void unsupported() {
        ScenarioDataset ds = dataset(ReconScenario.CLEAN_DAY);
        ScenarioDataset odd = new ScenarioDataset(
                ACCT,
                ds.businessDate(),
                0,
                List.of(),
                List.of(new LedgerSeed(EntryType.BANK_FEE, 0, null, 100, Instant.EPOCH)),
                List.of(),
                List.of(),
                Set.of(),
                List.of());

        assertThatThrownBy(() -> seeder.seed(odd, "clean-day"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("BANK_FEE");
    }
}
