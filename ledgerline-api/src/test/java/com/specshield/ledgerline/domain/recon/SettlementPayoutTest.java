package com.specshield.ledgerline.domain.recon;

import static com.specshield.ledgerline.domain.recon.ReconFixtures.BANK_CUTOFF;
import static com.specshield.ledgerline.domain.recon.ReconFixtures.CALENDAR;
import static com.specshield.ledgerline.domain.recon.ReconFixtures.DAY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SettlementPayoutTest {

    static SettlementLine reversalOf(String payoutId) {
        return new SettlementLine(
                null,
                6,
                "txn_rev",
                "po_99999999aaaa",
                Instant.parse("2026-12-25T00:00:00Z"),
                ReportingCategory.PAYOUT_REVERSAL,
                null,
                null,
                16843,
                0,
                16843,
                Instant.parse("2026-12-25T00:00:00Z"),
                DAY,
                "Payout failed",
                null,
                payoutId);
    }

    @Test
    @DisplayName("the fixture's payout row becomes one PAID payout for minus its net, expected on its effective date")
    void deriveFromFixture() {
        List<SettlementPayout> payouts =
                SettlementPayout.derive(ReconFixtures.settlementLines(), CALENDAR, BANK_CUTOFF);

        assertThat(payouts).singleElement().satisfies(p -> {
            assertThat(p.payoutId()).isEqualTo(ReconFixtures.PAYOUT_ID);
            assertThat(p.amountMinor()).isEqualTo(16843);
            assertThat(p.status()).isEqualTo(PayoutStatus.PAID);
            assertThat(p.effectiveAt()).isEqualTo(Instant.parse("2026-12-24T00:00:00Z"));
            assertThat(p.expectedArrivalDate()).isEqualTo(LocalDate.parse("2026-12-24"));
            assertThat(p.referenceToken()).isEqualTo("PO-7F3A9C21");
            assertThat(p.descriptor()).isEqualTo("MOCKPAY");
            assertThat(p.traceId()).isEqualTo("000000010000001");
        });
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({
        "2026-12-24T00:00:00Z, 2026-12-24",
        "2026-12-24T20:59:59Z, 2026-12-24",
        "2026-12-24T21:00:00Z, 2026-12-28",
        "2026-12-24T23:30:00Z, 2026-12-28",
        "2026-12-25T00:00:00Z, 2026-12-28",
        "2026-12-26T09:00:00Z, 2026-12-28",
        "2026-12-28T09:00:00Z, 2026-12-28"
    })
    @DisplayName("arrival is the effective date before the 21:00 UTC cutoff on a business day, else the next one")
    void expectedArrival(String effective, String arrival) {
        assertThat(SettlementPayout.expectedArrival(Instant.parse(effective), CALENDAR, BANK_CUTOFF))
                .isEqualTo(LocalDate.parse(arrival));
    }

    @Test
    @DisplayName("a payout_reversal naming the payout makes it FAILED; others stay PAID")
    void reversalFails() {
        String other = "po_0123456789abcdef";
        List<SettlementLine> lines = List.of(
                ReconFixtures.payoutRow(1, ReconFixtures.PAYOUT_ID, -16843, ReconFixtures.PAYOUT_AT),
                ReconFixtures.payoutRow(2, other, -500, ReconFixtures.PAYOUT_AT),
                reversalOf(ReconFixtures.PAYOUT_ID));

        List<SettlementPayout> payouts = SettlementPayout.derive(lines, CALENDAR, BANK_CUTOFF);

        assertThat(payouts).extracting(SettlementPayout::payoutId).containsExactly(ReconFixtures.PAYOUT_ID, other);
        assertThat(payouts)
                .extracting(SettlementPayout::status)
                .containsExactly(PayoutStatus.FAILED, PayoutStatus.PAID);
        assertThat(payouts.get(1).referenceToken()).isEqualTo("PO-01234567");
    }

    @Test
    @DisplayName("only a payout_reversal line can fail a payout; a related_payout_id on any other line is ignored")
    void onlyReversalsFail() {
        SettlementLine fee = new SettlementLine(
                null,
                2,
                "txn_fee",
                ReconFixtures.PAYOUT_ID,
                ReconFixtures.PAYOUT_AT,
                ReportingCategory.FEE,
                null,
                null,
                -100,
                0,
                -100,
                ReconFixtures.PAYOUT_AT,
                DAY,
                "Fee for payout",
                null,
                ReconFixtures.PAYOUT_ID);
        List<SettlementLine> lines =
                List.of(ReconFixtures.payoutRow(1, ReconFixtures.PAYOUT_ID, -16843, ReconFixtures.PAYOUT_AT), fee);
        assertThat(SettlementPayout.derive(lines, CALENDAR, BANK_CUTOFF)
                        .getFirst()
                        .status())
                .isEqualTo(PayoutStatus.PAID);
    }

    @Test
    @DisplayName("a payout row without its own effective time uses the row's creation time")
    void effectiveFallsBackToCreated() {
        SettlementLine row = new SettlementLine(
                null,
                1,
                "txn_p",
                "po_abcdefab0000",
                null,
                ReportingCategory.PAYOUT,
                null,
                null,
                -100,
                0,
                -100,
                Instant.parse("2026-12-24T23:30:00Z"),
                DAY,
                "MOCKPAY PAYOUT",
                null,
                null);
        SettlementPayout p =
                SettlementPayout.derive(List.of(row), CALENDAR, BANK_CUTOFF).getFirst();
        assertThat(p.effectiveAt()).isEqualTo(Instant.parse("2026-12-24T23:30:00Z"));
        assertThat(p.expectedArrivalDate()).isEqualTo(LocalDate.parse("2026-12-28"));
        assertThat(p.traceId()).isNull();
    }

    @Test
    @DisplayName("invalid payout rows and ids are rejected")
    void invalid() {
        SettlementLine noId = ReconFixtures.payoutRow(1, null, -100, ReconFixtures.PAYOUT_AT);
        assertThatThrownBy(() -> SettlementPayout.derive(List.of(noId), CALENDAR, BANK_CUTOFF))
                .hasMessageContaining("payout row 1 has no automatic_payout_id");
        SettlementLine positive = ReconFixtures.payoutRow(1, ReconFixtures.PAYOUT_ID, 100, ReconFixtures.PAYOUT_AT);
        assertThatThrownBy(() -> SettlementPayout.derive(List.of(positive), CALENDAR, BANK_CUTOFF))
                .hasMessageContaining("amount must be positive, was -100");
        SettlementLine zero = ReconFixtures.payoutRow(1, ReconFixtures.PAYOUT_ID, 0, ReconFixtures.PAYOUT_AT);
        assertThatThrownBy(() -> SettlementPayout.derive(List.of(zero), CALENDAR, BANK_CUTOFF))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SettlementPayout.referenceToken("pay_12345678"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SettlementPayout.referenceToken("po_1234567"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SettlementPayout.referenceToken(null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(SettlementPayout.referenceToken("po_abcdef12")).isEqualTo("PO-ABCDEF12");
        assertThat(SettlementPayout.derive(List.of(reversalOf("po_x")), CALENDAR, BANK_CUTOFF))
                .isEmpty();
    }
}
