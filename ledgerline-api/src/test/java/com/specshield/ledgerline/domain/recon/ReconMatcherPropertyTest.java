package com.specshield.ledgerline.domain.recon;

import static com.specshield.ledgerline.domain.recon.MatcherData.DAY;
import static com.specshield.ledgerline.domain.recon.MatcherData.PAYOUT_AT;
import static org.assertj.core.api.Assertions.assertThat;

import com.specshield.ledgerline.domain.ledger.EntryType;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Label;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

/** jqwik runs on its own JUnit Platform engine and reads {@code @Label}, not {@code @DisplayName}. */
class ReconMatcherPropertyTest {

    /** One charge: its gross, the share of its net refunded (0 = no refund, at most 99 %) and which of two payouts settles it. */
    record Charge(long gross, int refundPercent, int payout) {}

    @Provide
    Arbitrary<List<Charge>> days() {
        return Combinators.combine(
                        Arbitraries.longs().between(100, 200_000),
                        Arbitraries.integers().between(0, 99),
                        Arbitraries.integers().between(0, 1))
                .as(Charge::new)
                .list()
                .ofMinSize(1)
                .ofMaxSize(8);
    }

    @Property(tries = 300)
    @Label("a clean generated day (charges, refunds, one or two payouts, their deposits) has no breaks")
    void cleanDaysHaveNoBreaks(@ForAll("days") List<Charge> charges) {
        MatcherData d = new MatcherData();
        Instant created = Instant.parse("2026-12-23T08:00:00Z");
        int lines = 0;
        for (int i = 0; i < charges.size(); i++) {
            Charge c = charges.get(i);
            String payoutId = payoutId(c.payout());
            String paymentId = "mp_gen_" + i;
            long fee = (c.gross() * 290 + 5000) / 10_000 + 30;
            long net = c.gross() - fee;
            Instant at = created.plusSeconds(60L * i);
            d.ledger.add(new LedgerItem(
                    UUID.nameUUIDFromBytes(("capture-" + i).getBytes()),
                    EntryType.CAPTURE,
                    paymentId,
                    null,
                    null,
                    c.gross(),
                    fee,
                    net,
                    at));
            d.lines.add(d.line(
                    "txn_gen_c" + i,
                    ReportingCategory.CHARGE,
                    paymentId,
                    payoutId,
                    null,
                    c.gross(),
                    fee,
                    at.toString()));
            lines++;
            if (c.refundPercent() > 0) {
                long refund = Math.max(1, net * c.refundPercent() / 100);
                Instant refundAt = at.plusSeconds(30);
                d.ledger.add(new LedgerItem(
                        UUID.nameUUIDFromBytes(("refund-" + i).getBytes()),
                        EntryType.REFUND,
                        paymentId,
                        null,
                        null,
                        -refund,
                        0,
                        -refund,
                        refundAt));
                d.lines.add(d.line(
                        "txn_gen_r" + i,
                        ReportingCategory.REFUND,
                        paymentId,
                        payoutId,
                        null,
                        -refund,
                        0,
                        refundAt.toString()));
                lines++;
            }
        }
        int payouts = 0;
        for (int p = 0; p < 2; p++) {
            String payoutId = payoutId(p);
            if (d.lines.stream().anyMatch(l -> payoutId.equals(l.payoutId()))) {
                d.payout(payoutId, PAYOUT_AT, "00000001000000" + p);
                String token = SettlementPayout.referenceToken(payoutId);
                d.credit("165", d.payouts.getLast().amountMinor(), DAY, token, "MOCKPAY TRANSFER " + token);
                payouts++;
            }
        }

        ReconOutcome out = d.match();

        assertThat(out.breaks()).isEmpty();
        assertThat(out.matches())
                .extracting(MatchResult::rule)
                .allMatch(Set.of(MatchRule.R1, MatchRule.R2, MatchRule.R3)::contains);
        assertThat(out.matches()).filteredOn(m -> m.rule() == MatchRule.R1).hasSize(lines);
        assertThat(out.matches()).filteredOn(m -> m.rule() == MatchRule.R2).hasSize(payouts);
        assertThat(out.postings()).hasSize(payouts);
        assertThat(out.reconcilingItems()).isEmpty();
    }

    private static String payoutId(int p) {
        return "po_0000000" + p + "a1b2c3d4e5f6a7b8";
    }
}
