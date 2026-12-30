package com.specshield.ledgerline.domain.ledger;

import static com.specshield.ledgerline.domain.ledger.LedgerFixtures.ORDER_ID;
import static com.specshield.ledgerline.domain.ledger.LedgerFixtures.PAYMENT_ID;
import static com.specshield.ledgerline.domain.ledger.LedgerFixtures.PAYOUT_ID;
import static com.specshield.ledgerline.domain.ledger.LedgerFixtures.T0;
import static com.specshield.ledgerline.domain.ledger.LedgerFixtures.credits;
import static com.specshield.ledgerline.domain.ledger.LedgerFixtures.debits;
import static com.specshield.ledgerline.domain.ledger.LedgerFixtures.source;
import static org.assertj.core.api.Assertions.assertThat;

import com.specshield.ledgerline.domain.Money;
import java.util.UUID;
import java.util.function.LongFunction;
import net.jqwik.api.Assume;
import net.jqwik.api.ForAll;
import net.jqwik.api.Label;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.LongRange;

/** jqwik runs on its own JUnit Platform engine and reads {@code @Label}, not {@code @DisplayName}. */
class PostingRulesPropertyTest {

    private static final long DISPUTE_FEE = 1500;

    /** Every posting factory, driven by one amount in cents. */
    enum Factory {
        CAPTURE(g -> PostingRules.capture(source(), ORDER_ID, PAYMENT_ID, Money.usd(g), FeeSchedule.DEFAULT)),
        REFUND(g -> PostingRules.refund(source(), ORDER_ID, PAYMENT_ID, Money.usd(g))),
        DISPUTE(g -> PostingRules.dispute(source(), ORDER_ID, PAYMENT_ID, Money.usd(g), Money.usd(DISPUTE_FEE))),
        FEE_ADJUSTMENT_UP(g -> PostingRules.feeAdjustment(source(), ORDER_ID, PAYMENT_ID, g)),
        FEE_ADJUSTMENT_DOWN(g -> PostingRules.feeAdjustment(source(), ORDER_ID, PAYMENT_ID, -g)),
        PAYOUT(g -> PostingRules.payout(source(), PAYOUT_ID, Money.usd(g))),
        PAYOUT_REVERSAL(g -> PostingRules.payoutReversal(source(), PAYOUT_ID, Money.usd(g))),
        BANK_DEPOSIT(g -> PostingRules.bankDeposit(source(), PAYOUT_ID, Money.usd(g))),
        BANK_FEE(g -> PostingRules.bankFee(source(), Money.usd(g))),
        UNIDENTIFIED_RECEIPT(g -> PostingRules.unidentifiedReceipt(source(), Money.usd(g))),
        WRITE_OFF_UP(g -> PostingRules.writeOff(source(), AccountCode.PROCESSOR_RECEIVABLE, g)),
        WRITE_OFF_DOWN(g -> PostingRules.writeOff(source(), AccountCode.CASH_BANK, -g)),
        OPENING_BALANCE(g -> PostingRules.openingBalance(source(), Money.usd(g))),
        REVERSAL(g -> PostingRules.reversal(
                PostingRules.refund(source(), ORDER_ID, PAYMENT_ID, Money.usd(g)), UUID.randomUUID(), T0));

        private final LongFunction<JournalEntry> post;

        Factory(LongFunction<JournalEntry> post) {
            this.post = post;
        }
    }

    @Property(tries = 2000)
    @Label("every posting rule produces a balanced entry with positive USD lines")
    void everyPostingBalances(@ForAll @LongRange(min = 1, max = 100_000_000) long gross, @ForAll Factory factory) {
        // A capture needs a fee smaller than the gross amount (ADR 0007, D3); below that it is rejected by design.
        Assume.that(factory != Factory.CAPTURE
                || FeeSchedule.DEFAULT.feeFor(Money.usd(gross)).amountMinor() < gross);

        JournalEntry entry = factory.post.apply(gross);

        assertThat(entry.lines()).hasSizeGreaterThanOrEqualTo(2);
        assertThat(debits(entry)).isEqualTo(credits(entry)).isPositive();
        assertThat(entry.lines()).allSatisfy(line -> {
            assertThat(line.amount().amountMinor()).isPositive();
            assertThat(line.amount().currency()).isEqualTo(Money.USD);
        });
        assertThat(entry.total().amountMinor()).isEqualTo(debits(entry));
    }
}
