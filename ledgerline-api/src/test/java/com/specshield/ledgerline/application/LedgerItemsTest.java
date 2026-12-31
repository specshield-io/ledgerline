package com.specshield.ledgerline.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.specshield.ledgerline.domain.Money;
import com.specshield.ledgerline.domain.ledger.AccountCode;
import com.specshield.ledgerline.domain.ledger.EntrySource;
import com.specshield.ledgerline.domain.ledger.EntryType;
import com.specshield.ledgerline.domain.ledger.JournalEntry;
import com.specshield.ledgerline.domain.ledger.JournalLine;
import com.specshield.ledgerline.domain.ledger.PostingRules;
import com.specshield.ledgerline.domain.recon.LedgerItem;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class LedgerItemsTest {

    static final Instant AT = Instant.parse("2026-12-23T14:05:00Z");
    static final UUID ORDER = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-7f3a9c210001");

    private static EntrySource source(int n) {
        return new EntrySource(
                UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-0000000000" + String.format("%02d", n)),
                "RECON_SEED",
                "seed-" + n,
                "mp_acct_7f3a9c21",
                AT);
    }

    @Test
    @DisplayName("captures, refunds, disputes and payout reversals become signed gross, fee and net")
    void items() {
        List<LedgerItem> items = LedgerItems.from(List.of(
                PostingRules.capture(source(1), ORDER, "mp_1", Money.usd(4999), Money.usd(175)),
                PostingRules.refund(source(2), ORDER, "mp_1", Money.usd(2000)),
                PostingRules.dispute(source(3), ORDER, "mp_1", Money.usd(4999), Money.usd(1500)),
                PostingRules.payoutReversal(source(4), "po_7f3a9c21d0e4", Money.usd(16843)),
                PostingRules.payout(source(5), "po_7f3a9c21d0e4", Money.usd(16843)),
                PostingRules.capture(source(6), ORDER, "mp_2", Money.usd(31), Money.zero())));

        assertThat(items)
                .extracting(LedgerItem::type)
                .containsExactly(
                        EntryType.CAPTURE,
                        EntryType.REFUND,
                        EntryType.DISPUTE,
                        EntryType.PAYOUT_REVERSAL,
                        EntryType.CAPTURE);
        LedgerItem capture = items.get(0);
        assertThat(capture.grossMinor()).isEqualTo(4999);
        assertThat(capture.feeMinor()).isEqualTo(175);
        assertThat(capture.netMinor()).isEqualTo(4824);
        assertThat(capture.paymentId()).isEqualTo("mp_1");
        assertThat(capture.orderId()).isEqualTo(ORDER);
        assertThat(capture.effectiveAt()).isEqualTo(AT);
        assertThat(capture.entryId()).isEqualTo(source(1).entryId());
        LedgerItem refund = items.get(1);
        assertThat(refund.grossMinor()).isEqualTo(-2000);
        assertThat(refund.feeMinor()).isZero();
        assertThat(refund.netMinor()).isEqualTo(-2000);
        LedgerItem dispute = items.get(2);
        assertThat(dispute.grossMinor()).isEqualTo(-4999);
        assertThat(dispute.feeMinor()).isEqualTo(1500);
        assertThat(dispute.netMinor()).isEqualTo(-6499);
        LedgerItem reversal = items.get(3);
        assertThat(reversal.grossMinor()).isEqualTo(16843);
        assertThat(reversal.netMinor()).isEqualTo(16843);
        assertThat(reversal.payoutId()).isEqualTo("po_7f3a9c21d0e4");
        assertThat(items.get(4).feeMinor()).isZero();
        assertThat(items.get(4).grossMinor()).isEqualTo(31);
    }

    @Test
    @DisplayName("an entry a REVERSAL points at is left out; the reversal itself is not an item")
    void reversed() {
        JournalEntry capture = PostingRules.capture(source(1), ORDER, "mp_1", Money.usd(4999), Money.usd(175));
        JournalEntry reversal = PostingRules.reversal(capture, source(2).entryId(), AT);
        JournalEntry kept = PostingRules.capture(source(3), ORDER, "mp_3", Money.usd(2500), Money.usd(103));

        assertThat(LedgerItems.from(List.of(capture, reversal, kept)))
                .extracting(LedgerItem::paymentId)
                .containsExactly("mp_3");
    }

    @Test
    @DisplayName("only the 4000 credit and the 6000 debit make a capture's gross and fee")
    void captureLines() {
        JournalEntry odd = new JournalEntry(
                source(7).entryId(),
                EntryType.CAPTURE,
                "RECON_SEED",
                "odd",
                "mp_acct_7f3a9c21",
                null,
                "mp_odd",
                null,
                null,
                "capture with an extra pair of lines",
                AT,
                List.of(
                        JournalLine.debit(AccountCode.PROCESSOR_RECEIVABLE, Money.usd(900)),
                        JournalLine.debit(AccountCode.PROCESSOR_FEES, Money.usd(100)),
                        JournalLine.credit(AccountCode.SALES_REVENUE, Money.usd(1000)),
                        JournalLine.debit(AccountCode.SALES_REVENUE, Money.usd(7)),
                        JournalLine.credit(AccountCode.PROCESSOR_FEES, Money.usd(7))));

        LedgerItem item = LedgerItems.from(List.of(odd)).getFirst();

        assertThat(item.grossMinor()).isEqualTo(1000);
        assertThat(item.feeMinor()).isEqualTo(100);
    }
}
