package com.specshield.ledgerline.mockpay;

import static com.specshield.ledgerline.ReconSamples.ACCOUNT;
import static com.specshield.ledgerline.ReconSamples.DAY;
import static com.specshield.ledgerline.ReconSamples.PAYOUT_AT;
import static com.specshield.ledgerline.ReconSamples.PAYOUT_ID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.specshield.ledgerline.ReconSamples;
import com.specshield.ledgerline.application.ProcessorSettlementSource.GeneratedSettlement;
import com.specshield.ledgerline.application.ProcessorSettlementSource.PayoutPlan;
import com.specshield.ledgerline.application.ProcessorSettlementSource.ProcessorActivity;
import com.specshield.ledgerline.application.ProcessorSettlementSource.SettlementRequest;
import com.specshield.ledgerline.domain.recon.MockPaySettlementCsv;
import com.specshield.ledgerline.domain.recon.ReportingCategory;
import com.specshield.ledgerline.domain.recon.SettlementFile;
import com.specshield.ledgerline.domain.recon.SettlementLine;
import com.specshield.ledgerline.domain.recon.SettlementPayout;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class MockPaySettlementFileGeneratorTest {

    final MockPaySettlementFileGenerator generator = new MockPaySettlementFileGenerator(ReconSamples.calendar());

    private static SettlementFile parse(GeneratedSettlement g) {
        return MockPaySettlementCsv.parse(ACCOUNT, DAY, g.itemizedFileName(), g.itemizedCsv(), g.balanceCsv());
    }

    private static SettlementRequest request(
            long starting, List<ProcessorActivity> activity, List<PayoutPlan> payouts, Set<String> duplicates) {
        return new SettlementRequest(ACCOUNT, DAY, starting, activity, payouts, duplicates);
    }

    @Test
    @DisplayName("3 charges and 1 refund make one payout row of -168.43 and a balance summary that ties")
    void example() {
        GeneratedSettlement g = generator.generate(ReconSamples.exampleSettlement(ACCOUNT));

        assertThat(g.itemizedFileName()).isEqualTo("mockpay_settlement_mp_acct_7f3a9c21_20261224.csv");
        SettlementFile file = parse(g);
        SettlementLine payout = file.lines().getLast();
        assertThat(payout.category()).isEqualTo(ReportingCategory.PAYOUT);
        assertThat(payout.lineNo()).isEqualTo(5);
        assertThat(payout.netMinor()).isEqualTo(-16843);
        assertThat(payout.grossMinor()).isEqualTo(-16843);
        assertThat(payout.feeMinor()).isZero();
        assertThat(payout.traceId()).isEqualTo(ReconSamples.TRACE_ID);
        assertThat(payout.balanceTransactionId()).isEqualTo("txn_7f3a9c21d0e4b8a1c2d3e4f5");
        assertThat(payout.createdAt()).isEqualTo(PAYOUT_AT);
        assertThat(payout.availableOn()).isEqualTo(DAY);
        assertThat(payout.description()).isEqualTo("MOCKPAY PAYOUT");

        var s = file.summary();
        assertThat(s.startingMinor()).isZero();
        assertThat(s.activityMinor()).isEqualTo(16843);
        assertThat(s.payoutsMinor()).isEqualTo(16843);
        assertThat(s.endingMinor()).isEqualTo(s.startingMinor() + s.activityMinor() - s.payoutsMinor());
        assertThat(s.endingMinor()).isZero();

        List<SettlementPayout> payouts =
                SettlementPayout.derive(file.lines(), ReconSamples.calendar(), LocalTime.of(21, 0));
        assertThat(payouts).singleElement().satisfies(p -> {
            assertThat(p.amountMinor()).isEqualTo(16843);
            assertThat(p.referenceToken()).isEqualTo("PO-7F3A9C21");
        });
    }

    @Test
    @DisplayName("the activity rows and the balance summary are the committed MockPay fixtures, byte for byte")
    void matchesFixtures() {
        GeneratedSettlement g = generator.generate(ReconSamples.exampleSettlement(ACCOUNT));

        assertThat(g.balanceCsv())
                .isEqualTo(ReconSamples.resource("mockpay/mockpay_balance_mp_acct_7f3a9c21_20261224.csv"));
        List<String> fixture =
                ReconSamples.resource("mockpay/" + g.itemizedFileName()).lines().toList();
        List<String> written = g.itemizedCsv().lines().toList();
        assertThat(written).hasSize(fixture.size());
        // The fixture's payout row has its own balance transaction id; everything before it is identical.
        assertThat(written.subList(0, 5)).isEqualTo(fixture.subList(0, 5));
        assertThat(MockPaySettlementFileGenerator.balanceFileName(ACCOUNT, DAY))
                .isEqualTo("mockpay_balance_mp_acct_7f3a9c21_20261224.csv");
    }

    @Test
    @DisplayName("a duplicated balance transaction is written twice but counted once in the payout and the summary")
    void duplicates() {
        SettlementRequest r = request(
                0,
                ReconSamples.exampleActivity(),
                List.of(ReconSamples.examplePayout()),
                Set.of("txn_7f3a9c210000000000000002"));

        SettlementFile file = parse(generator.generate(r));

        assertThat(file.lines()).hasSize(6);
        assertThat(file.lines().get(1).balanceTransactionId()).isEqualTo("txn_7f3a9c210000000000000002");
        assertThat(file.lines().get(2).balanceTransactionId()).isEqualTo("txn_7f3a9c210000000000000002");
        assertThat(file.lines().get(2).lineNo()).isEqualTo(3);
        assertThat(file.lines().get(2).netMinor()).isEqualTo(file.lines().get(1).netMinor());
        assertThat(file.lines().getLast().netMinor()).isEqualTo(-16843);
        assertThat(file.summary().activityMinor()).isEqualTo(16843);
        assertThat(file.summary().endingMinor()).isZero();
    }

    @Test
    @DisplayName("rows are grouped by payout in plan order and by creation time; unsettled rows come last")
    void orderingAndUnsettled() {
        String second = "po_0a1b2c3d4e5f6a7b8c9d0e1f";
        Instant secondAt = Instant.parse("2026-12-24T12:00:00Z");
        List<ProcessorActivity> activity = new ArrayList<>(List.of(
                ReconSamples.activity(5, ReportingCategory.CHARGE, 5, "2026-12-23T22:30:00Z", 1000, 59, null),
                ReconSamples.activity(4, ReportingCategory.CHARGE, 4, "2026-12-23T10:00:00Z", 3000, 117, second),
                ReconSamples.activity(3, ReportingCategory.CHARGE, 3, "2026-12-23T09:00:00Z", 2000, 88, PAYOUT_ID),
                ReconSamples.activity(2, ReportingCategory.CHARGE, 2, "2026-12-23T08:00:00Z", 2500, 103, PAYOUT_ID)));
        SettlementRequest r = request(
                5000,
                activity,
                List.of(ReconSamples.examplePayout(), new PayoutPlan(second, secondAt, "000000010000002", null)),
                Set.of());

        SettlementFile file = parse(generator.generate(r));

        assertThat(file.lines())
                .extracting(SettlementLine::balanceTransactionId)
                .containsExactly(
                        "txn_7f3a9c210000000000000002",
                        "txn_7f3a9c210000000000000003",
                        "txn_7f3a9c21d0e4b8a1c2d3e4f5",
                        "txn_7f3a9c210000000000000004",
                        "txn_0a1b2c3d4e5f6a7b8c9d0e1f",
                        "txn_7f3a9c210000000000000005");
        assertThat(file.lines()).extracting(SettlementLine::lineNo).containsExactly(1, 2, 3, 4, 5, 6);
        assertThat(file.lines().get(2).netMinor()).isEqualTo(-(2397 + 1912));
        assertThat(file.lines().get(3).payoutEffectiveAt()).isEqualTo(secondAt);
        assertThat(file.lines().get(3).availableOn()).isEqualTo(DAY);
        assertThat(file.lines().get(4).netMinor()).isEqualTo(-2883);
        SettlementLine unsettled = file.lines().get(5);
        assertThat(unsettled.payoutId()).isNull();
        assertThat(unsettled.payoutEffectiveAt()).isNull();
        // Created on Wednesday 2026-12-23: available the next business day.
        assertThat(unsettled.availableOn()).isEqualTo(LocalDate.parse("2026-12-24"));
        var s = file.summary();
        assertThat(s.startingMinor()).isEqualTo(5000);
        assertThat(s.activityMinor()).isEqualTo(2397 + 1912 + 2883 + 941);
        assertThat(s.payoutsMinor()).isEqualTo(2397 + 1912 + 2883);
        assertThat(s.endingMinor()).isEqualTo(5000 + 941);
    }

    @Test
    @DisplayName("an amount override replaces the payout row's net, and the summary counts the override")
    void override() {
        SettlementRequest r = request(
                0,
                ReconSamples.exampleActivity(),
                List.of(new PayoutPlan(PAYOUT_ID, PAYOUT_AT, null, -16900L)),
                Set.of());

        SettlementFile file = parse(generator.generate(r));

        assertThat(file.lines().getLast().netMinor()).isEqualTo(-16900);
        assertThat(file.lines().getLast().traceId()).isNull();
        assertThat(file.summary().payoutsMinor()).isEqualTo(16900);
        assertThat(file.summary().endingMinor()).isEqualTo(16843 - 16900);
    }

    @Test
    @DisplayName("a payout_reversal row keeps its related payout id")
    void reversal() {
        ProcessorActivity reversal = new ProcessorActivity(
                "txn_7f3a9c210000000000000009",
                ReportingCategory.PAYOUT_REVERSAL,
                null,
                null,
                16843,
                0,
                Instant.parse("2026-12-23T23:00:00Z"),
                null,
                PAYOUT_ID,
                "MOCKPAY PAYOUT REVERSAL");
        List<ProcessorActivity> activity = new ArrayList<>(ReconSamples.exampleActivity());
        activity.add(reversal);

        SettlementFile file =
                parse(generator.generate(request(0, activity, List.of(ReconSamples.examplePayout()), Set.of())));

        assertThat(file.lines().getLast().relatedPayoutId()).isEqualTo(PAYOUT_ID);
        assertThat(SettlementPayout.derive(file.lines(), ReconSamples.calendar(), LocalTime.of(21, 0))
                        .getFirst()
                        .status())
                .hasToString("FAILED");
        assertThat(file.summary().endingMinor()).isEqualTo(16843);
    }

    @Test
    @DisplayName("invalid plans are rejected: payout rows in the activity, unplanned or repeated payouts, bad amounts")
    void invalid() {
        ProcessorActivity payoutRow =
                ReconSamples.activity(9, ReportingCategory.PAYOUT, 1, "2026-12-23T10:00:00Z", -100, 0, PAYOUT_ID);
        assertThatThrownBy(() -> generator.generate(
                        request(0, List.of(payoutRow), List.of(ReconSamples.examplePayout()), Set.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("payout rows come from the payout plans");
        assertThatThrownBy(() -> generator.generate(request(0, ReconSamples.exampleActivity(), List.of(), Set.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("which is not planned");
        assertThatThrownBy(() -> generator.generate(request(
                        0,
                        ReconSamples.exampleActivity(),
                        List.of(ReconSamples.examplePayout(), ReconSamples.examplePayout()),
                        Set.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("planned twice");
        assertThatThrownBy(() -> generator.generate(request(
                        0,
                        ReconSamples.exampleActivity(),
                        List.of(new PayoutPlan(PAYOUT_ID, PAYOUT_AT, null, 0L)),
                        Set.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("row net must be negative, was 0");
        assertThatThrownBy(() -> generator.generate(
                        request(0, List.of(), List.of(new PayoutPlan(PAYOUT_ID, PAYOUT_AT, null, null)), Set.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("row net must be negative");
        assertThatThrownBy(() -> generator.generate(
                        request(0, List.of(), List.of(new PayoutPlan("po_short", PAYOUT_AT, null, -1L)), Set.of())))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
