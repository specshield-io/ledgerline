package com.specshield.ledgerline.application;

import com.specshield.ledgerline.domain.Money;
import com.specshield.ledgerline.domain.Order;
import com.specshield.ledgerline.domain.OrderStore;
import com.specshield.ledgerline.domain.ledger.EntrySource;
import com.specshield.ledgerline.domain.ledger.JournalEntry;
import com.specshield.ledgerline.domain.ledger.PostingRules;
import com.specshield.ledgerline.domain.recon.LedgerSeed;
import com.specshield.ledgerline.domain.recon.OrderSeed;
import com.specshield.ledgerline.domain.recon.ScenarioDataset;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Seeds a scenario's synthetic business day directly (ADR 0007, D12): its orders through the same {@link OrderStore}
 * the demo seed uses, MockPay's record of each payment through {@link ProviderLedger} (recorded, then SUCCEEDED, so the
 * status reconciliation sees agreeing data), and its journal entries through {@link LedgerService}. One transaction.
 */
@Service
public class ReconDatasetSeeder {

    public static final String SOURCE_RECON_SEED = "RECON_SEED";
    public static final String SOURCE_PAYOUT_NOTIFICATION = "PAYOUT_NOTIFICATION";
    public static final String SOURCE_OPENING_BALANCE = "OPENING_BALANCE";
    /** Orders are created this long before MockPay captured them. */
    static final Duration CREATED_BEFORE_CAPTURE = Duration.ofMinutes(2);

    private final OrderStore orders;
    private final ProviderLedger provider;
    private final LedgerService ledger;

    public ReconDatasetSeeder(OrderStore orders, ProviderLedger provider, LedgerService ledger) {
        this.orders = orders;
        this.provider = provider;
        this.ledger = ledger;
    }

    /** @param slug the scenario, recorded as the journal's created_by {@code recon:<slug>} */
    @Transactional
    public void seed(ScenarioDataset dataset, String slug) {
        String actor = "recon:" + slug;
        String account = dataset.processorAccountId();
        Map<Integer, OrderSeed> byNumber = new HashMap<>();
        for (OrderSeed seed : dataset.orders()) {
            byNumber.put(seed.n(), seed);
            long sequence = DemoDataService.sequenceFor(seed.status());
            orders.insert(new Order(
                    seed.orderId(),
                    seed.merchantRef(),
                    seed.amountMinor(),
                    Money.USD,
                    seed.status(),
                    seed.refundedMinor(),
                    sequence,
                    0,
                    seed.capturedAt().minus(CREATED_BEFORE_CAPTURE),
                    seed.capturedAt(),
                    seed.capturedAt()));
            provider.record(
                    seed.paymentId(),
                    seed.orderId(),
                    seed.amountMinor(),
                    Money.USD,
                    sequence,
                    seed.capturedAt().minus(CREATED_BEFORE_CAPTURE));
            provider.settleSucceeded(seed.paymentId(), seed.capturedAt());
        }
        for (LedgerSeed seed : dataset.ledger()) {
            ledger.post(entry(account, seed, byNumber.get(seed.orderN())), actor);
        }
    }

    private JournalEntry entry(String account, LedgerSeed seed, OrderSeed order) {
        Money amount = Money.usd(seed.amountMinor());
        return switch (seed.type()) {
            case OPENING_BALANCE ->
                PostingRules.openingBalance(source(SOURCE_OPENING_BALANCE, account, account, seed), amount);
            case CAPTURE ->
                PostingRules.capture(
                        source(SOURCE_RECON_SEED, account + ":capture:" + seed.orderN(), account, seed),
                        order.orderId(),
                        order.paymentId(),
                        amount,
                        ledger.feeSchedule());
            case REFUND ->
                PostingRules.refund(
                        source(SOURCE_RECON_SEED, account + ":refund:" + seed.orderN(), account, seed),
                        order.orderId(),
                        order.paymentId(),
                        amount);
            case PAYOUT ->
                PostingRules.payout(
                        source(SOURCE_PAYOUT_NOTIFICATION, seed.payoutId(), account, seed), seed.payoutId(), amount);
            default -> throw new IllegalArgumentException("scenarios do not seed " + seed.type() + " entries");
        };
    }

    private EntrySource source(String type, String id, String account, LedgerSeed seed) {
        return new EntrySource(ledger.newEntryId(), type, id, account, seed.effectiveAt());
    }
}
