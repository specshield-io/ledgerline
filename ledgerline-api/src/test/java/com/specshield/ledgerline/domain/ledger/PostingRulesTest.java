package com.specshield.ledgerline.domain.ledger;

import static com.specshield.ledgerline.domain.ledger.AccountCode.CASH_BANK;
import static com.specshield.ledgerline.domain.ledger.AccountCode.CASH_IN_TRANSIT;
import static com.specshield.ledgerline.domain.ledger.AccountCode.DISPUTE_FEES;
import static com.specshield.ledgerline.domain.ledger.AccountCode.OPENING_BALANCE_EQUITY;
import static com.specshield.ledgerline.domain.ledger.AccountCode.PROCESSOR_FEES;
import static com.specshield.ledgerline.domain.ledger.AccountCode.PROCESSOR_RECEIVABLE;
import static com.specshield.ledgerline.domain.ledger.AccountCode.RECON_WRITE_OFFS;
import static com.specshield.ledgerline.domain.ledger.AccountCode.REFUNDS_AND_CHARGEBACKS;
import static com.specshield.ledgerline.domain.ledger.AccountCode.SALES_REVENUE;
import static com.specshield.ledgerline.domain.ledger.AccountCode.SUSPENSE;
import static com.specshield.ledgerline.domain.ledger.JournalLine.credit;
import static com.specshield.ledgerline.domain.ledger.JournalLine.debit;
import static com.specshield.ledgerline.domain.ledger.LedgerFixtures.ACCT;
import static com.specshield.ledgerline.domain.ledger.LedgerFixtures.ENTRY_ID;
import static com.specshield.ledgerline.domain.ledger.LedgerFixtures.ORDER_ID;
import static com.specshield.ledgerline.domain.ledger.LedgerFixtures.PAYMENT_ID;
import static com.specshield.ledgerline.domain.ledger.LedgerFixtures.PAYOUT_ID;
import static com.specshield.ledgerline.domain.ledger.LedgerFixtures.T0;
import static com.specshield.ledgerline.domain.ledger.LedgerFixtures.source;
import static com.specshield.ledgerline.domain.ledger.LedgerFixtures.usd;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.specshield.ledgerline.domain.Money;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PostingRulesTest {

    private static void assertHeader(JournalEntry e, EntryType type) {
        assertThat(e.id()).isEqualTo(ENTRY_ID);
        assertThat(e.type()).isEqualTo(type);
        assertThat(e.sourceType()).isEqualTo("RECON_SEED");
        assertThat(e.sourceId()).isEqualTo("seed-1");
        assertThat(e.processorAccountId()).isEqualTo(ACCT);
        assertThat(e.effectiveAt()).isEqualTo(T0);
        assertThat(e.reversesEntryId()).isNull();
    }

    private static void assertPaymentIds(JournalEntry e) {
        assertThat(e.orderId()).isEqualTo(ORDER_ID);
        assertThat(e.paymentId()).isEqualTo(PAYMENT_ID);
        assertThat(e.payoutId()).isNull();
    }

    private static void assertPayoutIds(JournalEntry e) {
        assertThat(e.orderId()).isNull();
        assertThat(e.paymentId()).isNull();
        assertThat(e.payoutId()).isEqualTo(PAYOUT_ID);
    }

    private static void assertNoIds(JournalEntry e) {
        assertThat(e.orderId()).isNull();
        assertThat(e.paymentId()).isNull();
        assertThat(e.payoutId()).isNull();
    }

    @Test
    @DisplayName("capture books Dr 1100 gross-fee, Dr 6000 fee, Cr 4000 gross")
    void capture() {
        JournalEntry e = PostingRules.capture(source(), ORDER_ID, PAYMENT_ID, usd(4999), usd(175));
        assertHeader(e, EntryType.CAPTURE);
        assertPaymentIds(e);
        assertThat(e.description()).isEqualTo("Capture of payment " + PAYMENT_ID);
        assertThat(e.lines())
                .containsExactly(
                        debit(PROCESSOR_RECEIVABLE, usd(4824)),
                        debit(PROCESSOR_FEES, usd(175)),
                        credit(SALES_REVENUE, usd(4999)));
    }

    @Test
    @DisplayName("capture with a fee schedule computes the fee and delegates")
    void captureWithSchedule() {
        JournalEntry e = PostingRules.capture(source(), ORDER_ID, PAYMENT_ID, usd(12_000), FeeSchedule.DEFAULT);
        assertThat(e.lines())
                .containsExactly(
                        debit(PROCESSOR_RECEIVABLE, usd(11_622)),
                        debit(PROCESSOR_FEES, usd(378)),
                        credit(SALES_REVENUE, usd(12_000)));
    }

    @Test
    @DisplayName("capture with a zero fee books no fee line")
    void captureZeroFee() {
        JournalEntry e = PostingRules.capture(source(), ORDER_ID, PAYMENT_ID, usd(100), Money.zero());
        assertThat(e.lines()).containsExactly(debit(PROCESSOR_RECEIVABLE, usd(100)), credit(SALES_REVENUE, usd(100)));
    }

    @Test
    @DisplayName("capture rejects a fee equal to or larger than the gross amount")
    void captureFeeNotSmallerThanGross() {
        assertThatThrownBy(() -> PostingRules.capture(source(), ORDER_ID, PAYMENT_ID, usd(30), usd(30)))
                .isInstanceOf(UnbalancedEntryException.class)
                .hasMessageContaining("fee 30 must be smaller than gross 30");
        assertThatThrownBy(() -> PostingRules.capture(source(), ORDER_ID, PAYMENT_ID, usd(30), usd(31)))
                .isInstanceOf(UnbalancedEntryException.class);
        assertThat(PostingRules.capture(source(), ORDER_ID, PAYMENT_ID, usd(31), FeeSchedule.DEFAULT)
                        .lines())
                .as("the scheduled fee is waived on a micro-payment")
                .containsExactly(debit(PROCESSOR_RECEIVABLE, usd(31)), credit(SALES_REVENUE, usd(31)));
        assertThat(PostingRules.capture(source(), ORDER_ID, PAYMENT_ID, usd(32), FeeSchedule.DEFAULT)
                        .lines()
                        .getFirst())
                .isEqualTo(debit(PROCESSOR_RECEIVABLE, usd(1)));
    }

    @Test
    @DisplayName("refund books Dr 4900 / Cr 1100")
    void refund() {
        JournalEntry e = PostingRules.refund(source(), ORDER_ID, PAYMENT_ID, usd(2500));
        assertHeader(e, EntryType.REFUND);
        assertPaymentIds(e);
        assertThat(e.description()).isEqualTo("Refund of payment " + PAYMENT_ID);
        assertThat(e.lines())
                .containsExactly(debit(REFUNDS_AND_CHARGEBACKS, usd(2500)), credit(PROCESSOR_RECEIVABLE, usd(2500)));
    }

    @Test
    @DisplayName("dispute books Dr 4900 amount, Dr 6010 fee / Cr 1100 amount plus fee")
    void dispute() {
        JournalEntry e = PostingRules.dispute(source(), ORDER_ID, PAYMENT_ID, usd(8999), usd(1500));
        assertHeader(e, EntryType.DISPUTE);
        assertPaymentIds(e);
        assertThat(e.description()).isEqualTo("Dispute on payment " + PAYMENT_ID);
        assertThat(e.lines())
                .containsExactly(
                        debit(REFUNDS_AND_CHARGEBACKS, usd(8999)),
                        debit(DISPUTE_FEES, usd(1500)),
                        credit(PROCESSOR_RECEIVABLE, usd(10_499)));
    }

    @Test
    @DisplayName("dispute with a zero fee books no dispute-fee line")
    void disputeZeroFee() {
        JournalEntry e = PostingRules.dispute(source(), ORDER_ID, PAYMENT_ID, usd(100), Money.zero());
        assertThat(e.lines())
                .containsExactly(debit(REFUNDS_AND_CHARGEBACKS, usd(100)), credit(PROCESSOR_RECEIVABLE, usd(100)));
    }

    @Test
    @DisplayName("a positive fee adjustment books Dr 6000 / Cr 1100, a negative one the mirror, zero is rejected")
    void feeAdjustment() {
        JournalEntry more = PostingRules.feeAdjustment(source(), ORDER_ID, PAYMENT_ID, 12);
        assertHeader(more, EntryType.FEE_ADJUSTMENT);
        assertPaymentIds(more);
        assertThat(more.description()).isEqualTo("Fee adjustment on payment " + PAYMENT_ID);
        assertThat(more.lines()).containsExactly(debit(PROCESSOR_FEES, usd(12)), credit(PROCESSOR_RECEIVABLE, usd(12)));

        JournalEntry less = PostingRules.feeAdjustment(source(), ORDER_ID, PAYMENT_ID, -12);
        assertThat(less.lines()).containsExactly(debit(PROCESSOR_RECEIVABLE, usd(12)), credit(PROCESSOR_FEES, usd(12)));

        assertThat(PostingRules.feeAdjustment(source(), ORDER_ID, PAYMENT_ID, 1).lines())
                .containsExactly(debit(PROCESSOR_FEES, usd(1)), credit(PROCESSOR_RECEIVABLE, usd(1)));
        assertThatThrownBy(() -> PostingRules.feeAdjustment(source(), ORDER_ID, PAYMENT_ID, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("fee adjustment must not be zero");
        assertThatThrownBy(() -> PostingRules.feeAdjustment(source(), ORDER_ID, PAYMENT_ID, Long.MIN_VALUE))
                .isInstanceOf(ArithmeticException.class);
    }

    @Test
    @DisplayName("payout books Dr 1010 / Cr 1100")
    void payout() {
        JournalEntry e = PostingRules.payout(source(), PAYOUT_ID, usd(50_000));
        assertHeader(e, EntryType.PAYOUT);
        assertPayoutIds(e);
        assertThat(e.description()).isEqualTo("Payout " + PAYOUT_ID);
        assertThat(e.lines())
                .containsExactly(debit(CASH_IN_TRANSIT, usd(50_000)), credit(PROCESSOR_RECEIVABLE, usd(50_000)));
    }

    @Test
    @DisplayName("payout reversal books Dr 1100 / Cr 1010")
    void payoutReversal() {
        JournalEntry e = PostingRules.payoutReversal(source(), PAYOUT_ID, usd(50_000));
        assertHeader(e, EntryType.PAYOUT_REVERSAL);
        assertPayoutIds(e);
        assertThat(e.description()).isEqualTo("Reversal of failed payout " + PAYOUT_ID);
        assertThat(e.lines())
                .containsExactly(debit(PROCESSOR_RECEIVABLE, usd(50_000)), credit(CASH_IN_TRANSIT, usd(50_000)));
    }

    @Test
    @DisplayName("bank deposit books Dr 1000 / Cr 1010")
    void bankDeposit() {
        JournalEntry e = PostingRules.bankDeposit(source(), PAYOUT_ID, usd(50_000));
        assertHeader(e, EntryType.BANK_DEPOSIT);
        assertPayoutIds(e);
        assertThat(e.description()).isEqualTo("Bank deposit of payout " + PAYOUT_ID);
        assertThat(e.lines()).containsExactly(debit(CASH_BANK, usd(50_000)), credit(CASH_IN_TRANSIT, usd(50_000)));
    }

    @Test
    @DisplayName("bank fee books Dr 6020 / Cr 1000")
    void bankFee() {
        JournalEntry e = PostingRules.bankFee(source(), usd(1500));
        assertHeader(e, EntryType.BANK_FEE);
        assertNoIds(e);
        assertThat(e.description()).isEqualTo("Bank fee");
        assertThat(e.lines()).containsExactly(debit(AccountCode.BANK_FEES, usd(1500)), credit(CASH_BANK, usd(1500)));
    }

    @Test
    @DisplayName("unidentified receipt books Dr 1000 / Cr 1900")
    void unidentifiedReceipt() {
        JournalEntry e = PostingRules.unidentifiedReceipt(source(), usd(777));
        assertHeader(e, EntryType.UNIDENTIFIED_RECEIPT);
        assertNoIds(e);
        assertThat(e.description()).isEqualTo("Unidentified bank receipt");
        assertThat(e.lines()).containsExactly(debit(CASH_BANK, usd(777)), credit(SUSPENSE, usd(777)));
    }

    @Test
    @DisplayName("opening balance books Dr 1000 / Cr 3000")
    void openingBalance() {
        JournalEntry e = PostingRules.openingBalance(source(), usd(1_000_000));
        assertHeader(e, EntryType.OPENING_BALANCE);
        assertNoIds(e);
        assertThat(e.description()).isEqualTo("Opening balance");
        assertThat(e.lines())
                .containsExactly(debit(CASH_BANK, usd(1_000_000)), credit(OPENING_BALANCE_EQUITY, usd(1_000_000)));
    }

    @Test
    @DisplayName("a positive write-off effect debits the account against 6900, a negative one credits it")
    void writeOff() {
        JournalEntry up = PostingRules.writeOff(source(), PROCESSOR_RECEIVABLE, 42);
        assertHeader(up, EntryType.WRITE_OFF);
        assertNoIds(up);
        assertThat(up.description()).isEqualTo("Write-off against account 1100");
        assertThat(up.lines()).containsExactly(debit(PROCESSOR_RECEIVABLE, usd(42)), credit(RECON_WRITE_OFFS, usd(42)));

        JournalEntry down = PostingRules.writeOff(source(), PROCESSOR_RECEIVABLE, -42);
        assertThat(down.lines())
                .containsExactly(debit(RECON_WRITE_OFFS, usd(42)), credit(PROCESSOR_RECEIVABLE, usd(42)));
        assertThat(PostingRules.writeOff(source(), CASH_BANK, 1).lines())
                .containsExactly(debit(CASH_BANK, usd(1)), credit(RECON_WRITE_OFFS, usd(1)));
    }

    @Test
    @DisplayName("a write-off rejects a zero effect, a null account and the write-off account itself")
    void writeOffValidation() {
        assertThatThrownBy(() -> PostingRules.writeOff(source(), CASH_BANK, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("write-off must not be zero");
        assertThatThrownBy(() -> PostingRules.writeOff(source(), RECON_WRITE_OFFS, 5))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("write-off account itself");
        assertThatThrownBy(() -> PostingRules.writeOff(source(), null, 5)).isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("a reversal mirrors every line and points at the original entry")
    void reversal() {
        JournalEntry original = PostingRules.capture(source(), ORDER_ID, PAYMENT_ID, usd(4999), FeeSchedule.DEFAULT);
        UUID newId = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-0000000000ff");
        Instant at = T0.plusSeconds(3600);

        JournalEntry r = PostingRules.reversal(original, newId, at);

        assertThat(r.id()).isEqualTo(newId);
        assertThat(r.type()).isEqualTo(EntryType.REVERSAL);
        assertThat(r.sourceType()).isEqualTo("REVERSAL");
        assertThat(r.sourceId()).isEqualTo(ENTRY_ID.toString());
        assertThat(r.reversesEntryId()).isEqualTo(ENTRY_ID);
        assertThat(r.processorAccountId()).isEqualTo(ACCT);
        assertThat(r.orderId()).isEqualTo(ORDER_ID);
        assertThat(r.paymentId()).isEqualTo(PAYMENT_ID);
        assertThat(r.payoutId()).isNull();
        assertThat(r.effectiveAt()).isEqualTo(at);
        assertThat(r.description()).isEqualTo("Reversal of entry " + ENTRY_ID);
        assertThat(r.lines())
                .containsExactly(
                        credit(PROCESSOR_RECEIVABLE, usd(4824)),
                        credit(PROCESSOR_FEES, usd(175)),
                        debit(SALES_REVENUE, usd(4999)));
        assertThat(PostingRules.reversal(PostingRules.payout(source(), PAYOUT_ID, usd(5)), newId, at)
                        .payoutId())
                .isEqualTo(PAYOUT_ID);
    }
}
