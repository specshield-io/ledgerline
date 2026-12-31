package com.specshield.ledgerline.domain.recon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.specshield.ledgerline.domain.Money;
import com.specshield.ledgerline.domain.OrderStatus;
import com.specshield.ledgerline.domain.ledger.EntryType;
import com.specshield.ledgerline.domain.ledger.FeeSchedule;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ScenarioDatasetsTest {

    static final String ACCT = "mp_acct_0a1b2c3d";
    static final LocalDate D = LocalDate.parse("2026-12-24");
    static final BusinessCalendar CALENDAR = MatcherData.CALENDAR;

    static ScenarioDataset build(ReconScenario s) {
        return build(s, ACCT);
    }

    static ScenarioDataset build(ReconScenario s, String acct) {
        return ScenarioDatasets.build(s, acct, D, FeeSchedule.DEFAULT, 1500, 1_500_000, "000123456789", CALENDAR);
    }

    static ProcessorActivity charge(ScenarioDataset ds, int n) {
        return ds.activity().stream()
                .filter(a -> a.balanceTransactionId().equals(DeterministicIds.balanceTransactionId(ACCT, "charge", n)))
                .findFirst()
                .orElse(null);
    }

    static long fee(long gross) {
        return FeeSchedule.DEFAULT.feeFor(Money.usd(gross)).amountMinor();
    }

    static String payout(int k) {
        return DeterministicIds.payoutId(ACCT, k);
    }

    @ParameterizedTest
    @EnumSource(ReconScenario.class)
    @DisplayName("the same scenario, account and settings always give an equal dataset; another account does not")
    void deterministic(ReconScenario s) {
        assertThat(build(s)).isEqualTo(build(s));
        assertThat(build(s, "mp_acct_99999999")).isNotEqualTo(build(s));
    }

    @Test
    @DisplayName("the base day: 40 orders, captures, one refund, one payout and one bank credit for it")
    void baseDay() {
        ScenarioDataset ds = build(ReconScenario.CLEAN_DAY);

        assertThat(ds.processorAccountId()).isEqualTo(ACCT);
        assertThat(ds.businessDate()).isEqualTo(D);
        assertThat(ds.processorStartingBalanceMinor()).isZero();
        assertThat(ds.orders()).hasSize(40);
        OrderSeed first = ds.orders().getFirst();
        assertThat(first.n()).isEqualTo(1);
        assertThat(first.amountMinor()).isEqualTo(500 + 7919);
        assertThat(first.merchantRef()).isEqualTo("recon-0a1b2c3d-01");
        assertThat(first.status()).isEqualTo(OrderStatus.PARTIALLY_REFUNDED);
        assertThat(first.refundedMinor()).isEqualTo(2000);
        assertThat(first.orderId()).isEqualTo(DeterministicIds.orderId(ACCT, 1));
        assertThat(first.paymentId()).isEqualTo(DeterministicIds.paymentId(ACCT, 1));
        assertThat(first.capturedAt()).isEqualTo(Instant.parse("2026-12-23T09:12:00Z"));
        assertThat(ds.orders().get(3).amountMinor()).isEqualTo(500 + (4 * 7919) % 24501);
        assertThat(ds.orders().get(1).status()).isEqualTo(OrderStatus.PAID);
        assertThat(ds.orders().get(1).refundedMinor()).isZero();
        assertThat(ds.orders().get(37).capturedAt()).isEqualTo(Instant.parse("2026-12-23T16:36:00Z"));
        assertThat(ds.orders().get(38).capturedAt()).isEqualTo(Instant.parse("2026-12-23T22:15:00Z"));
        assertThat(ds.orders().get(39).capturedAt()).isEqualTo(Instant.parse("2026-12-23T22:45:00Z"));
        assertThat(ds.orders().get(39).merchantRef()).isEqualTo("recon-0a1b2c3d-40");

        assertThat(ds.ledger()).hasSize(42);
        assertThat(ds.ledger().getFirst())
                .isEqualTo(new LedgerSeed(
                        EntryType.OPENING_BALANCE, 0, null, 1_500_000, Instant.parse("2026-12-23T00:00:00Z")));
        assertThat(ds.ledger().get(1))
                .isEqualTo(new LedgerSeed(EntryType.CAPTURE, 1, null, 8419, Instant.parse("2026-12-23T09:12:00Z")));
        assertThat(ds.ledger().getLast())
                .isEqualTo(new LedgerSeed(EntryType.REFUND, 1, null, 2000, Instant.parse("2026-12-23T19:20:00Z")));

        assertThat(ds.activity()).hasSize(41);
        ProcessorActivity c1 = charge(ds, 1);
        assertThat(c1.category()).isEqualTo(ReportingCategory.CHARGE);
        assertThat(c1.grossMinor()).isEqualTo(8419);
        assertThat(c1.feeMinor()).isEqualTo(fee(8419));
        assertThat(c1.payoutId()).isEqualTo(payout(1));
        assertThat(c1.paymentId()).isEqualTo(first.paymentId());
        assertThat(c1.orderId()).isEqualTo(first.orderId());
        assertThat(c1.createdAt()).isEqualTo(first.capturedAt());
        assertThat(c1.description()).isEqualTo("Ledgerline demo order");
        assertThat(charge(ds, 39).payoutId()).isNull();
        assertThat(charge(ds, 40).payoutId()).isNull();
        ProcessorActivity refund = ds.activity().getLast();
        assertThat(refund.category()).isEqualTo(ReportingCategory.REFUND);
        assertThat(refund.grossMinor()).isEqualTo(-2000);
        assertThat(refund.feeMinor()).isZero();
        assertThat(refund.paymentId()).isEqualTo(first.paymentId());
        assertThat(refund.createdAt()).isEqualTo(Instant.parse("2026-12-23T19:20:00Z"));
        assertThat(refund.payoutId()).isEqualTo(payout(1));
        assertThat(refund.description()).isEqualTo("refund on Ledgerline demo order");

        assertThat(ds.payouts())
                .containsExactly(new PayoutPlan(
                        payout(1), Instant.parse("2026-12-24T00:00:00Z"), DeterministicIds.traceId(ACCT, 1), null));
        assertThat(ds.duplicateBalanceTransactionIds()).isEmpty();

        long payoutA = ds.activity().stream()
                .filter(a -> payout(1).equals(a.payoutId()))
                .mapToLong(a -> a.grossMinor() - a.feeMinor())
                .sum();
        assertThat(ds.bankDays()).singleElement().satisfies(day -> {
            assertThat(day.asOf()).isEqualTo(D);
            assertThat(day.groupStatus()).isEqualTo(1);
            assertThat(day.byteIdenticalResendOfPrevious()).isFalse();
            String token = SettlementPayout.referenceToken(payout(1));
            assertThat(day.lines())
                    .containsExactly(new BankActivity(
                            "165",
                            payoutA,
                            D,
                            DeterministicIds.bankRef(ACCT, 1),
                            token,
                            "MOCKPAY TRANSFER " + token + " LEDGERLINE DEMO",
                            List.of("TRACE " + DeterministicIds.traceId(ACCT, 1))));
        });
    }

    @Test
    @DisplayName("each scenario changes only its own orders and lines")
    void deltas() {
        ScenarioDataset missedRefund = build(ReconScenario.MISSED_REFUND);
        assertThat(missedRefund.activity()).hasSize(42);
        ProcessorActivity extraRefund = missedRefund.activity().getLast();
        assertThat(extraRefund.category()).isEqualTo(ReportingCategory.REFUND);
        assertThat(extraRefund.paymentId()).isEqualTo(DeterministicIds.paymentId(ACCT, 2));
        assertThat(extraRefund.grossMinor()).isEqualTo(-2000);
        assertThat(extraRefund.createdAt()).isEqualTo(Instant.parse("2026-12-23T18:00:00Z"));
        assertThat(missedRefund.ledger()).hasSize(42);

        ScenarioDataset drift = build(ReconScenario.FEE_DRIFT);
        for (int n = 3; n <= 5; n++) {
            long gross = ScenarioDatasets.baseAmount(n);
            assertThat(charge(drift, n).feeMinor())
                    .isEqualTo(new FeeSchedule(310, 30).feeFor(Money.usd(gross)).amountMinor())
                    .isGreaterThan(fee(gross));
        }
        assertThat(charge(drift, 2).feeMinor()).isEqualTo(fee(ScenarioDatasets.baseAmount(2)));
        assertThat(charge(drift, 6).feeMinor()).isEqualTo(fee(ScenarioDatasets.baseAmount(6)));

        ProcessorActivity dispute =
                build(ReconScenario.UNBOOKED_DISPUTE).activity().getLast();
        assertThat(dispute.category()).isEqualTo(ReportingCategory.DISPUTE);
        assertThat(dispute.grossMinor()).isEqualTo(-ScenarioDatasets.baseAmount(6));
        assertThat(dispute.feeMinor()).isEqualTo(1500);
        assertThat(dispute.payoutId()).isEqualTo(payout(1));

        ProcessorActivity short7 = charge(build(ReconScenario.AMOUNT_MISMATCH), 7);
        assertThat(short7.grossMinor()).isEqualTo(ScenarioDatasets.baseAmount(7) - 499);
        assertThat(short7.feeMinor()).isEqualTo(fee(ScenarioDatasets.baseAmount(7) - 499));
        assertThat(charge(build(ReconScenario.AMOUNT_MISMATCH), 6).grossMinor())
                .isEqualTo(ScenarioDatasets.baseAmount(6));

        ScenarioDataset missing = build(ReconScenario.MISSING_ITEMS);
        assertThat(charge(missing, 8)).isNull();
        ProcessorActivity extra = charge(missing, 41);
        assertThat(extra.grossMinor()).isEqualTo(3300);
        assertThat(extra.payoutId()).isEqualTo(payout(1));
        assertThat(extra.createdAt()).isEqualTo(Instant.parse("2026-12-23T17:12:00Z"));
        assertThat(missing.orders()).hasSize(40);
        assertThat(missing.ledger()).filteredOn(l -> l.orderN() == 8).hasSize(1);

        assertThat(build(ReconScenario.DUPLICATE_SETTLEMENT_LINE).duplicateBalanceTransactionIds())
                .containsExactly(DeterministicIds.balanceTransactionId(ACCT, "charge", 9));
    }

    @Test
    @DisplayName("holiday-in-transit: payout H at D 23:30Z, credited on the next business day")
    void holiday() {
        ScenarioDataset ds = build(ReconScenario.HOLIDAY_IN_TRANSIT);

        for (int n = 10; n <= 14; n++) {
            assertThat(charge(ds, n).payoutId()).isEqualTo(payout(2));
        }
        assertThat(charge(ds, 9).payoutId()).isEqualTo(payout(1));
        assertThat(charge(ds, 15).payoutId()).isEqualTo(payout(1));
        assertThat(ds.payouts().get(1))
                .isEqualTo(new PayoutPlan(
                        payout(2), Instant.parse("2026-12-24T23:30:00Z"), DeterministicIds.traceId(ACCT, 2), null));
        assertThat(ds.bankDays()).hasSize(2);
        BankDay day2 = ds.bankDays().get(1);
        assertThat(day2.asOf()).isEqualTo(LocalDate.parse("2026-12-28"));
        BankActivity credit = day2.lines().getFirst();
        assertThat(credit.valueDate()).isEqualTo(LocalDate.parse("2026-12-28"));
        assertThat(credit.customerRef()).isEqualTo(SettlementPayout.referenceToken(payout(2)));
        long h = ds.activity().stream()
                .filter(a -> payout(2).equals(a.payoutId()))
                .mapToLong(a -> a.grossMinor() - a.feeMinor())
                .sum();
        assertThat(credit.amountMinor()).isEqualTo(h);
        long day1Closing =
                1_500_000 + ds.bankDays().getFirst().lines().getFirst().amountMinor();
        assertThat(ScenarioDatasets.openingOf(ds, 0, 1_500_000)).isEqualTo(1_500_000);
        assertThat(ScenarioDatasets.openingOf(ds, 1, 1_500_000)).isEqualTo(day1Closing);
    }

    @Test
    @DisplayName("payout-failed: F is pre-booked from its notification and reversed by MockPay")
    void payoutFailed() {
        ScenarioDataset ds = build(ReconScenario.PAYOUT_FAILED);

        long f = ds.activity().stream()
                .filter(a -> payout(3).equals(a.payoutId()))
                .mapToLong(a -> a.grossMinor() - a.feeMinor())
                .sum();
        assertThat(ds.activity().stream().filter(a -> payout(3).equals(a.payoutId())))
                .hasSize(3);
        assertThat(ds.ledger())
                .contains(new LedgerSeed(EntryType.PAYOUT, 0, payout(3), f, Instant.parse("2026-12-24T00:05:00Z")));
        ProcessorActivity reversal = ds.activity().getLast();
        assertThat(reversal.category()).isEqualTo(ReportingCategory.PAYOUT_REVERSAL);
        assertThat(reversal.grossMinor()).isEqualTo(f);
        assertThat(reversal.payoutId()).isNull();
        assertThat(reversal.relatedPayoutId()).isEqualTo(payout(3));
        assertThat(reversal.createdAt()).isEqualTo(Instant.parse("2026-12-24T06:00:00Z"));
        assertThat(ds.payouts()).extracting(PayoutPlan::payoutId).containsExactly(payout(1), payout(3));
        assertThat(ds.bankDays().getFirst().lines()).hasSize(1);
    }

    @Test
    @DisplayName("unexpected items and ambiguous payouts add bank lines with their own references")
    void bankLines() {
        List<BankActivity> unexpected =
                build(ReconScenario.UNEXPECTED_BANK_ITEMS).bankDays().getFirst().lines();
        assertThat(unexpected).extracting(BankActivity::typeCode).containsExactly("165", "142", "698");
        assertThat(unexpected.get(1).amountMinor()).isEqualTo(25_000);
        assertThat(unexpected.get(1).customerRef()).isNull();
        assertThat(unexpected.get(1).text()).isEqualTo("ACH CREDIT SYNTHETIC CUSTOMER CO");
        assertThat(unexpected.get(2).amountMinor()).isEqualTo(3500);
        assertThat(unexpected.get(2).text()).isEqualTo("MONTHLY SERVICE FEE");

        ScenarioDataset ambiguous = build(ReconScenario.AMBIGUOUS_PAYOUT);
        assertThat(ambiguous.orders().get(19).amountMinor())
                .isEqualTo(ambiguous.orders().get(17).amountMinor());
        assertThat(ambiguous.orders().get(20).amountMinor())
                .isEqualTo(ambiguous.orders().get(18).amountMinor());
        assertThat(charge(ambiguous, 18).payoutId()).isEqualTo(payout(4));
        assertThat(charge(ambiguous, 21).payoutId()).isEqualTo(payout(5));
        List<BankActivity> lines = ambiguous.bankDays().getFirst().lines();
        assertThat(lines).hasSize(3);
        assertThat(lines.get(1).amountMinor()).isEqualTo(lines.get(2).amountMinor());
        assertThat(lines.get(1).text()).isEqualTo("MOCKPAY TRANSFER");
        assertThat(lines.get(1).customerRef()).isNull();
        assertThat(lines.get(1).continuations()).isEmpty();

        List<String> refs = build(ReconScenario.BAD_DAY).bankDays().stream()
                .flatMap(d -> d.lines().stream())
                .map(BankActivity::bankRef)
                .toList();
        assertThat(refs).doesNotHaveDuplicates().hasSize(6);
    }

    @Test
    @DisplayName("bank-file-resend: day 2 resends day 1, day 3 corrects it with the same opening")
    void resend() {
        ScenarioDataset ds = build(ReconScenario.BANK_FILE_RESEND);

        assertThat(ds.bankDays()).hasSize(3);
        BankDay day1 = ds.bankDays().get(0);
        BankDay day2 = ds.bankDays().get(1);
        BankDay day3 = ds.bankDays().get(2);
        assertThat(day2.byteIdenticalResendOfPrevious()).isTrue();
        assertThat(day2.lines()).isEqualTo(day1.lines());
        assertThat(day3.groupStatus()).isEqualTo(3);
        assertThat(day3.asOf()).isEqualTo(D);
        assertThat(day3.lines().getFirst().text()).endsWith(" LEDGERLINE DEMO CORRECTED");
        assertThat(day3.lines().getFirst().amountMinor())
                .isEqualTo(day1.lines().getFirst().amountMinor());
        assertThat(ScenarioDatasets.openingOf(ds, 2, 1_500_000)).isEqualTo(1_500_000);
        assertThat(ScenarioDatasets.openingOf(ds, 1, 1_500_000)).isEqualTo(1_500_000);
        assertThat(ScenarioDatasets.closing(day1, 100))
                .isEqualTo(100 + day1.lines().getFirst().amountMinor());
    }

    @Test
    @DisplayName("bad-day is every change except the clean day and the file resend")
    void badDay() {
        assertThat(ScenarioDatasets.deltas(ReconScenario.BAD_DAY))
                .isEqualTo(EnumSet.complementOf(
                        EnumSet.of(ReconScenario.CLEAN_DAY, ReconScenario.BANK_FILE_RESEND, ReconScenario.BAD_DAY)));
        assertThat(ScenarioDatasets.deltas(ReconScenario.FEE_DRIFT)).containsExactly(ReconScenario.FEE_DRIFT);
        ScenarioDataset ds = build(ReconScenario.BAD_DAY);
        assertThat(ds.payouts()).hasSize(5);
        assertThat(ds.bankDays()).hasSize(2);
        assertThat(ds.duplicateBalanceTransactionIds()).hasSize(1);
        Set<String> txns = new java.util.HashSet<>();
        assertThat(ds.activity()).allMatch(a -> txns.add(a.balanceTransactionId()));
    }

    @Test
    @DisplayName("scenarios have unique slugs, titles and texts; an unknown slug is rejected")
    void scenarios() {
        assertThat(ReconScenario.values()).hasSize(13);
        for (ReconScenario s : ReconScenario.values()) {
            assertThat(ReconScenario.fromSlug(s.slug())).isEqualTo(s);
            assertThat(s.title()).isNotBlank();
            assertThat(s.description()).isNotBlank();
            assertThat(s.watchFor()).isNotBlank();
        }
        assertThat(Arrays.stream(ReconScenario.values())
                        .map(ReconScenario::slug)
                        .distinct())
                .hasSize(13);
        assertThatThrownBy(() -> ReconScenario.fromSlug("good-day"))
                .isInstanceOf(UnknownReconScenarioException.class)
                .hasMessage("unknown reconciliation scenario: good-day");
        assertThatThrownBy(() -> build(ReconScenario.CLEAN_DAY, "acct_1")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> build(ReconScenario.CLEAN_DAY, "mp_acct_"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ScenarioDatasets.build(
                        ReconScenario.CLEAN_DAY, ACCT, D, FeeSchedule.DEFAULT, 1500, 1, null, CALENDAR))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("ids are deterministic, shaped as documented, and differ by account, kind and number")
    void ids() {
        assertThat(DeterministicIds.paymentId(ACCT, 1)).matches("mp_[0-9a-f]{24}");
        assertThat(DeterministicIds.balanceTransactionId(ACCT, "charge", 1)).matches("txn_[0-9a-f]{24}");
        assertThat(DeterministicIds.payoutId(ACCT, 1)).matches("po_[0-9a-f]{24}");
        assertThat(DeterministicIds.traceId(ACCT, 1)).matches("00000001[0-9]{7}");
        assertThat(DeterministicIds.bankRef(ACCT, 1)).matches("P[0-9]{7}");
        assertThat(DeterministicIds.orderId(ACCT, 1)).isEqualTo(DeterministicIds.orderId(ACCT, 1));
        assertThat(DeterministicIds.orderId(ACCT, 1)).isNotEqualTo(DeterministicIds.orderId(ACCT, 2));
        assertThat(DeterministicIds.paymentId(ACCT, 1)).isNotEqualTo(DeterministicIds.paymentId("mp_acct_1", 1));
        assertThat(DeterministicIds.balanceTransactionId(ACCT, "charge", 1))
                .isNotEqualTo(DeterministicIds.balanceTransactionId(ACCT, "refund", 1));
        Set<String> traces = new java.util.HashSet<>();
        Set<String> refs = new java.util.HashSet<>();
        for (int n = 0; n < 200; n++) {
            traces.add(DeterministicIds.traceId(ACCT, n));
            refs.add(DeterministicIds.bankRef(ACCT, n));
        }
        assertThat(traces).hasSize(200);
        assertThat(refs).hasSize(200);
        // SHA-256("mp_acct_0a1b2c3d:payment:1") starts with these 24 hex characters.
        assertThat(DeterministicIds.paymentId(ACCT, 1))
                .isEqualTo("mp_"
                        + java.util.HexFormat.of()
                                .formatHex(DeterministicIds.digest(ACCT, "payment", 1))
                                .substring(0, 24));
        assertThat(Objects.requireNonNull(DeterministicIds.digest(ACCT, "x", 1)))
                .hasSize(32);
    }

    @Test
    @DisplayName("break age counts business days; buckets are 0-1, 2-3, 4-7, 8-30 and >30")
    void aging() {
        Instant thursday = Instant.parse("2026-12-24T10:00:00Z");
        assertThat(BreakAging.ageBusinessDays(thursday, Instant.parse("2026-12-24T23:00:00Z"), CALENDAR))
                .isZero();
        assertThat(BreakAging.ageBusinessDays(thursday, Instant.parse("2026-12-29T00:00:00Z"), CALENDAR))
                .isEqualTo(2);
        assertThat(BreakAging.ageBusinessDays(thursday, Instant.parse("2026-12-20T00:00:00Z"), CALENDAR))
                .isZero();
        assertThat(List.of(0, 1, 2, 3, 4, 7, 8, 30, 31).stream().map(BreakAging::bucket))
                .containsExactly("0-1", "0-1", "2-3", "2-3", "4-7", "4-7", "8-30", "8-30", ">30");

        Instant sla = Instant.parse("2026-12-28T23:59:59Z");
        assertThat(BreakAging.slaBreached(BreakStatus.OPEN, sla, null, sla)).isFalse();
        assertThat(BreakAging.slaBreached(BreakStatus.OPEN, sla, null, sla.plusSeconds(1)))
                .isTrue();
        assertThat(BreakAging.slaBreached(BreakStatus.RESOLVED, sla, sla.minusSeconds(1), sla.plusSeconds(99)))
                .isFalse();
        assertThat(BreakAging.slaBreached(BreakStatus.AUTO_CLEARED, sla, sla.plusSeconds(1), sla.plusSeconds(2)))
                .isTrue();
        assertThat(BreakAging.slaBreached(BreakStatus.RESOLVED, sla, null, sla.plusSeconds(1)))
                .isTrue();
    }
}
