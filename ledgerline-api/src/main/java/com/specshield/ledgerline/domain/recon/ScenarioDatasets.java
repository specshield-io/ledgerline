package com.specshield.ledgerline.domain.recon;

import com.specshield.ledgerline.domain.Money;
import com.specshield.ledgerline.domain.OrderStatus;
import com.specshield.ledgerline.domain.ledger.EntryType;
import com.specshield.ledgerline.domain.ledger.FeeSchedule;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Builds the synthetic business day of each {@link ReconScenario} (ADR 0007, D12). Pure and deterministic: the same
 * scenario, account and settings always give an equal dataset.
 *
 * <p>The base day has 40 orders captured on D-1 (orders 39 and 40 after MockPay's 22:00Z cutoff, so unsettled), a
 * partial refund of order 1, one payout A effective D 00:00Z with everything else, and bank day 1 crediting A. Each
 * scenario changes its own order numbers, so {@code bad-day} is the union of every change except the clean day and
 * the file resend.
 */
public final class ScenarioDatasets {

    public static final int ORDERS = 40;
    public static final long REFUND_MINOR = 2000;
    static final int EXTRA_ORDER = 41;
    static final long EXTRA_ORDER_MINOR = 3300;
    static final long AMOUNT_SHORTFALL_MINOR = 499;
    static final long ACH_CREDIT_MINOR = 25_000;
    static final long SERVICE_FEE_MINOR = 3500;
    static final FeeSchedule DRIFTED_FEES = new FeeSchedule(310, 30);
    static final String ORDER_TEXT = "Ledgerline demo order";

    static final int PAYOUT_A = 1;
    static final int PAYOUT_H = 2;
    static final int PAYOUT_F = 3;
    static final int PAYOUT_B1 = 4;
    static final int PAYOUT_B2 = 5;

    private ScenarioDatasets() {}

    /** The scenarios whose changes a scenario applies: itself, or for {@code bad-day} every change but two. */
    static Set<ReconScenario> deltas(ReconScenario scenario) {
        if (scenario != ReconScenario.BAD_DAY) {
            return EnumSet.of(scenario);
        }
        Set<ReconScenario> all = EnumSet.allOf(ReconScenario.class);
        all.removeAll(EnumSet.of(ReconScenario.CLEAN_DAY, ReconScenario.BANK_FILE_RESEND, ReconScenario.BAD_DAY));
        return all;
    }

    /** Order n's amount: 500 + ((n * 7919) mod 24501) cents. */
    static long baseAmount(int n) {
        return 500 + Math.floorMod(n * 7919L, 24_501L);
    }

    /**
     * @param calendar business days, for the bank day after a holiday
     * @param accountRef the synthetic bank account, which every bank day is for
     */
    public static ScenarioDataset build(
            ReconScenario scenario,
            String acct,
            LocalDate d,
            FeeSchedule fees,
            long disputeFeeMinor,
            long openingMinor,
            String accountRef,
            BusinessCalendar calendar) {
        Objects.requireNonNull(accountRef, "accountRef");
        if (!acct.startsWith("mp_acct_") || acct.length() <= 8) {
            throw new IllegalArgumentException("processor account must be mp_acct_<id>, was " + acct);
        }
        return new Builder(deltas(scenario), scenario, acct, d, fees, disputeFeeMinor, openingMinor, calendar).build();
    }

    /**
     * The opening ledger balance of bank day {@code index}: {@code openingMinor} for the first, the earlier day's
     * opening for a day that reissues an earlier as-of date, otherwise the previous day's closing.
     */
    public static long openingOf(ScenarioDataset dataset, int index, long openingMinor) {
        List<BankDay> days = dataset.bankDays();
        long[] openings = new long[index + 1];
        openings[0] = openingMinor;
        for (int k = 1; k <= index; k++) {
            openings[k] = closing(days.get(k - 1), openings[k - 1]);
            for (int j = k - 1; j >= 0; j--) {
                if (days.get(j).asOf().equals(days.get(k).asOf())) {
                    openings[k] = openings[j];
                    break;
                }
            }
        }
        return openings[index];
    }

    static long closing(BankDay day, long opening) {
        long closing = opening;
        for (BankActivity line : day.lines()) {
            closing = Math.addExact(closing, line.signedAmountMinor());
        }
        return closing;
    }

    private static final class Builder {
        private final Set<ReconScenario> on;
        private final ReconScenario scenario;
        private final String acct;
        private final LocalDate d;
        private final FeeSchedule fees;
        private final long disputeFeeMinor;
        private final long openingMinor;
        private final BusinessCalendar calendar;
        private final Instant dStart;
        private final Instant dayBefore;

        Builder(
                Set<ReconScenario> on,
                ReconScenario scenario,
                String acct,
                LocalDate d,
                FeeSchedule fees,
                long disputeFeeMinor,
                long openingMinor,
                BusinessCalendar calendar) {
            this.on = on;
            this.scenario = scenario;
            this.acct = acct;
            this.d = d;
            this.fees = fees;
            this.disputeFeeMinor = disputeFeeMinor;
            this.openingMinor = openingMinor;
            this.calendar = calendar;
            this.dStart = d.atStartOfDay(ZoneOffset.UTC).toInstant();
            this.dayBefore = d.minusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        }

        private boolean has(ReconScenario delta) {
            return on.contains(delta);
        }

        long amount(int n) {
            if (has(ReconScenario.AMBIGUOUS_PAYOUT) && (n == 20 || n == 21)) {
                return baseAmount(n - 2);
            }
            return n == EXTRA_ORDER ? EXTRA_ORDER_MINOR : baseAmount(n);
        }

        Instant captured(int n) {
            if (n == 39) {
                return dayBefore.plus(Duration.ofHours(22).plusMinutes(15));
            }
            if (n == 40) {
                return dayBefore.plus(Duration.ofHours(22).plusMinutes(45));
            }
            return dayBefore.plus(Duration.ofHours(9).plusMinutes(12L * n));
        }

        /** The payout that settles order n, or null when it is unsettled. */
        String payoutFor(int n) {
            if (n == 39 || n == 40) {
                return null;
            }
            if (has(ReconScenario.HOLIDAY_IN_TRANSIT) && n >= 10 && n <= 14) {
                return payout(PAYOUT_H);
            }
            if (has(ReconScenario.PAYOUT_FAILED) && n >= 15 && n <= 17) {
                return payout(PAYOUT_F);
            }
            if (has(ReconScenario.AMBIGUOUS_PAYOUT) && (n == 18 || n == 19)) {
                return payout(PAYOUT_B1);
            }
            if (has(ReconScenario.AMBIGUOUS_PAYOUT) && (n == 20 || n == 21)) {
                return payout(PAYOUT_B2);
            }
            return payout(PAYOUT_A);
        }

        String payout(int k) {
            return DeterministicIds.payoutId(acct, k);
        }

        String token(int k) {
            return SettlementPayout.referenceToken(payout(k));
        }

        ScenarioDataset build() {
            List<OrderSeed> orders = new ArrayList<>();
            List<LedgerSeed> ledger = new ArrayList<>();
            List<ProcessorActivity> activity = new ArrayList<>();
            ledger.add(new LedgerSeed(EntryType.OPENING_BALANCE, 0, null, openingMinor, dayBefore));
            Instant refundAt = dayBefore.plus(Duration.ofHours(19).plusMinutes(20));
            for (int n = 1; n <= ORDERS; n++) {
                boolean refunded = n == 1;
                orders.add(new OrderSeed(
                        n,
                        DeterministicIds.orderId(acct, n),
                        "recon-" + acct.substring(8) + "-" + String.format("%02d", n),
                        amount(n),
                        refunded ? OrderStatus.PARTIALLY_REFUNDED : OrderStatus.PAID,
                        refunded ? REFUND_MINOR : 0,
                        DeterministicIds.paymentId(acct, n),
                        captured(n)));
                ledger.add(new LedgerSeed(EntryType.CAPTURE, n, null, amount(n), captured(n)));
                if (!(has(ReconScenario.MISSING_ITEMS) && n == 8)) {
                    activity.add(charge(n));
                }
            }
            ledger.add(new LedgerSeed(EntryType.REFUND, 1, null, REFUND_MINOR, refundAt));
            activity.add(line("refund", 1, ReportingCategory.REFUND, -REFUND_MINOR, 0, refundAt, payoutFor(1)));

            if (has(ReconScenario.MISSED_REFUND)) {
                activity.add(line(
                        "refund",
                        2,
                        ReportingCategory.REFUND,
                        -REFUND_MINOR,
                        0,
                        dayBefore.plus(Duration.ofHours(18)),
                        payoutFor(2)));
            }
            if (has(ReconScenario.UNBOOKED_DISPUTE)) {
                activity.add(line(
                        "dispute",
                        6,
                        ReportingCategory.DISPUTE,
                        -amount(6),
                        disputeFeeMinor,
                        dayBefore.plus(Duration.ofHours(20)),
                        payoutFor(6)));
            }
            if (has(ReconScenario.MISSING_ITEMS)) {
                activity.add(charge(EXTRA_ORDER));
            }

            Map<Integer, Instant> payoutTimes = new LinkedHashMap<>();
            payoutTimes.put(PAYOUT_A, dStart);
            if (has(ReconScenario.HOLIDAY_IN_TRANSIT)) {
                payoutTimes.put(PAYOUT_H, dStart.plus(Duration.ofHours(23).plusMinutes(30)));
            }
            if (has(ReconScenario.PAYOUT_FAILED)) {
                payoutTimes.put(PAYOUT_F, dStart);
            }
            if (has(ReconScenario.AMBIGUOUS_PAYOUT)) {
                payoutTimes.put(PAYOUT_B1, dStart);
                payoutTimes.put(PAYOUT_B2, dStart);
            }
            List<PayoutPlan> payouts = new ArrayList<>();
            payoutTimes.forEach(
                    (k, at) -> payouts.add(new PayoutPlan(payout(k), at, DeterministicIds.traceId(acct, k), null)));

            if (has(ReconScenario.PAYOUT_FAILED)) {
                long failed = netOf(activity, payout(PAYOUT_F));
                ledger.add(new LedgerSeed(
                        EntryType.PAYOUT, 0, payout(PAYOUT_F), failed, dStart.plus(Duration.ofMinutes(5))));
                activity.add(new ProcessorActivity(
                        DeterministicIds.balanceTransactionId(acct, "reversal", PAYOUT_F),
                        ReportingCategory.PAYOUT_REVERSAL,
                        null,
                        null,
                        failed,
                        0,
                        dStart.plus(Duration.ofHours(6)),
                        null,
                        payout(PAYOUT_F),
                        "MOCKPAY PAYOUT REVERSAL"));
            }

            Set<String> duplicates = has(ReconScenario.DUPLICATE_SETTLEMENT_LINE)
                    ? Set.of(DeterministicIds.balanceTransactionId(acct, "charge", 9))
                    : Set.of();

            return new ScenarioDataset(acct, d, 0, orders, ledger, activity, payouts, duplicates, bankDays(activity));
        }

        private ProcessorActivity charge(int n) {
            long gross = has(ReconScenario.AMOUNT_MISMATCH) && n == 7 ? amount(n) - AMOUNT_SHORTFALL_MINOR : amount(n);
            FeeSchedule schedule = has(ReconScenario.FEE_DRIFT) && n >= 3 && n <= 5 ? DRIFTED_FEES : fees;
            long fee = schedule.feeFor(Money.usd(gross)).amountMinor();
            Instant created = n == EXTRA_ORDER ? captured(EXTRA_ORDER) : captured(n);
            return line("charge", n, ReportingCategory.CHARGE, gross, fee, created, payoutFor(n));
        }

        private ProcessorActivity line(
                String kind,
                int n,
                ReportingCategory category,
                long gross,
                long fee,
                Instant created,
                String payoutId) {
            return new ProcessorActivity(
                    DeterministicIds.balanceTransactionId(acct, kind, n),
                    category,
                    DeterministicIds.paymentId(acct, n),
                    DeterministicIds.orderId(acct, n),
                    gross,
                    fee,
                    created,
                    payoutId,
                    null,
                    category == ReportingCategory.CHARGE ? ORDER_TEXT : kind + " on " + ORDER_TEXT);
        }

        private static long netOf(List<ProcessorActivity> activity, String payoutId) {
            long net = 0;
            for (ProcessorActivity a : activity) {
                if (payoutId.equals(a.payoutId())) {
                    net = Math.addExact(net, Math.subtractExact(a.grossMinor(), a.feeMinor()));
                }
            }
            return net;
        }

        private BankActivity deposit(int k, long amount, LocalDate valueDate, String suffix) {
            String token = token(k);
            return new BankActivity(
                    "165",
                    amount,
                    valueDate,
                    DeterministicIds.bankRef(acct, k),
                    token,
                    "MOCKPAY TRANSFER " + token + " LEDGERLINE DEMO" + suffix,
                    List.of("TRACE " + DeterministicIds.traceId(acct, k)));
        }

        private List<BankDay> bankDays(List<ProcessorActivity> activity) {
            List<BankActivity> day1 = new ArrayList<>();
            day1.add(deposit(PAYOUT_A, netOf(activity, payout(PAYOUT_A)), d, ""));
            if (has(ReconScenario.UNEXPECTED_BANK_ITEMS)) {
                day1.add(new BankActivity(
                        "142",
                        ACH_CREDIT_MINOR,
                        d,
                        DeterministicIds.bankRef(acct, 6),
                        null,
                        "ACH CREDIT SYNTHETIC CUSTOMER CO",
                        List.of()));
                day1.add(new BankActivity(
                        "698",
                        SERVICE_FEE_MINOR,
                        d,
                        DeterministicIds.bankRef(acct, 7),
                        null,
                        "MONTHLY SERVICE FEE",
                        List.of()));
            }
            if (has(ReconScenario.AMBIGUOUS_PAYOUT)) {
                long amount = netOf(activity, payout(PAYOUT_B1));
                for (int k : new int[] {PAYOUT_B1, PAYOUT_B2}) {
                    day1.add(new BankActivity(
                            "165", amount, d, DeterministicIds.bankRef(acct, k), null, "MOCKPAY TRANSFER", List.of()));
                }
            }
            List<BankDay> days = new ArrayList<>();
            days.add(new BankDay(d, 1, false, day1));
            if (has(ReconScenario.HOLIDAY_IN_TRANSIT)) {
                LocalDate next = calendar.nextBusinessDay(d);
                days.add(new BankDay(
                        next, 1, false, List.of(deposit(PAYOUT_H, netOf(activity, payout(PAYOUT_H)), next, ""))));
            }
            if (scenario == ReconScenario.BANK_FILE_RESEND) {
                days.add(new BankDay(d, 1, true, day1));
                List<BankActivity> corrected = new ArrayList<>(day1);
                corrected.set(0, deposit(PAYOUT_A, day1.getFirst().amountMinor(), d, " CORRECTED"));
                days.add(new BankDay(d, 3, false, corrected));
            }
            return days;
        }
    }
}
