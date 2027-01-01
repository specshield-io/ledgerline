package com.specshield.ledgerline.mockpay;

import com.specshield.ledgerline.application.ProcessorSettlementSource;
import com.specshield.ledgerline.domain.recon.BusinessCalendar;
import com.specshield.ledgerline.domain.recon.MockPaySettlementCsv;
import com.specshield.ledgerline.domain.recon.PayoutPlan;
import com.specshield.ledgerline.domain.recon.ProcessorActivity;
import com.specshield.ledgerline.domain.recon.ReportingCategory;
import com.specshield.ledgerline.domain.recon.SettlementBalanceSummary;
import com.specshield.ledgerline.domain.recon.SettlementLine;
import com.specshield.ledgerline.domain.recon.SettlementPayout;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Writes MockPay's synthetic daily settlement files (ADR 0007, D6a and D6b) from planned activity: the itemized CSV and
 * the balance summary. Deterministic, synthetic data only, and off unless {@code ledgerline.recon.enabled}.
 *
 * <p>Rows are grouped by payout in the order of the plans (unsettled rows last), and by creation time within a group.
 * Each group ends with its payout row, whose net is {@code -(sum of the group's net)} unless the plan overrides it. A
 * duplicated balance transaction is written twice, on consecutive lines, but counted once in the payout row and in the
 * balance summary, as if MockPay's export had repeated a row.
 */
@Component
@ConditionalOnProperty(name = "ledgerline.recon.enabled", havingValue = "true")
public class MockPaySettlementFileGenerator implements ProcessorSettlementSource {

    static final String PAYOUT_DESCRIPTION = "MOCKPAY PAYOUT";
    private static final DateTimeFormatter FILE_DATE = DateTimeFormatter.BASIC_ISO_DATE;

    private final BusinessCalendar calendar;

    public MockPaySettlementFileGenerator(BusinessCalendar calendar) {
        this.calendar = calendar;
    }

    public static String itemizedFileName(String processorAccountId, LocalDate businessDate) {
        return "mockpay_settlement_" + processorAccountId + "_" + FILE_DATE.format(businessDate) + ".csv";
    }

    public static String balanceFileName(String processorAccountId, LocalDate businessDate) {
        return "mockpay_balance_" + processorAccountId + "_" + FILE_DATE.format(businessDate) + ".csv";
    }

    /** @throws IllegalArgumentException for a payout row in the activity, or activity naming an unplanned payout */
    @Override
    public GeneratedSettlement generate(SettlementRequest request) {
        Map<String, PayoutPlan> plans = new LinkedHashMap<>();
        for (PayoutPlan plan : request.payouts()) {
            SettlementPayout.referenceToken(plan.payoutId());
            if (plans.putIfAbsent(plan.payoutId(), plan) != null) {
                throw new IllegalArgumentException("payout " + plan.payoutId() + " is planned twice");
            }
        }
        for (ProcessorActivity a : request.activity()) {
            if (a.category() == ReportingCategory.PAYOUT) {
                throw new IllegalArgumentException(
                        "payout rows come from the payout plans, not the activity: " + a.balanceTransactionId());
            }
            if (a.payoutId() != null && !plans.containsKey(a.payoutId())) {
                throw new IllegalArgumentException(
                        a.balanceTransactionId() + " names payout " + a.payoutId() + ", which is not planned");
            }
        }
        List<ProcessorActivity> byCreation = request.activity().stream()
                .sorted(Comparator.comparing(ProcessorActivity::createdAt))
                .toList();

        Writer writer = new Writer(request);
        for (PayoutPlan plan : plans.values()) {
            long groupNet = writer.group(byCreation, plan);
            long rowNet = plan.amountOverrideMinor() == null ? Math.negateExact(groupNet) : plan.amountOverrideMinor();
            writer.payoutRow(plan, rowNet);
        }
        writer.group(byCreation, null);

        long starting = request.startingBalanceMinor();
        long ending = Math.subtractExact(Math.addExact(starting, writer.activity), writer.payouts);
        SettlementBalanceSummary summary =
                new SettlementBalanceSummary(starting, writer.activity, writer.payouts, ending);
        return new GeneratedSettlement(
                itemizedFileName(request.processorAccountId(), request.businessDate()),
                MockPaySettlementCsv.writeItemized(writer.lines),
                MockPaySettlementCsv.writeBalance(summary, request.businessDate(), request.businessDate()));
    }

    /** Accumulates the lines, numbered from 1, and the balance summary totals. */
    private final class Writer {
        private final SettlementRequest request;
        private final List<SettlementLine> lines = new ArrayList<>();
        private long activity;
        private long payouts;

        Writer(SettlementRequest request) {
            this.request = request;
        }

        /** Writes the activity of one payout (or the unsettled activity for null) and returns its net, once each. */
        long group(List<ProcessorActivity> byCreation, PayoutPlan plan) {
            String payoutId = plan == null ? null : plan.payoutId();
            long net = 0;
            for (ProcessorActivity a : byCreation) {
                if (Objects.equals(a.payoutId(), payoutId)) {
                    SettlementLine line = activityLine(a, plan);
                    lines.add(line);
                    if (request.duplicateBalanceTransactionIds().contains(a.balanceTransactionId())) {
                        lines.add(activityLine(a, plan));
                    }
                    net = Math.addExact(net, line.netMinor());
                }
            }
            activity = Math.addExact(activity, net);
            return net;
        }

        /**
         * @throws IllegalArgumentException unless the row's net is negative (a payout moves money out of the balance)
         */
        void payoutRow(PayoutPlan plan, long rowNet) {
            if (rowNet >= 0) {
                throw new IllegalArgumentException(
                        "payout " + plan.payoutId() + " row net must be negative, was " + rowNet);
            }
            lines.add(new SettlementLine(
                    null,
                    lines.size() + 1,
                    "txn_" + plan.payoutId().substring("po_".length()),
                    plan.payoutId(),
                    plan.effectiveAt(),
                    ReportingCategory.PAYOUT,
                    null,
                    null,
                    rowNet,
                    0,
                    rowNet,
                    plan.effectiveAt(),
                    LocalDate.ofInstant(plan.effectiveAt(), ZoneOffset.UTC),
                    PAYOUT_DESCRIPTION,
                    plan.traceId(),
                    null));
            payouts = Math.subtractExact(payouts, rowNet);
        }

        private SettlementLine activityLine(ProcessorActivity a, PayoutPlan plan) {
            LocalDate availableOn = plan == null
                    ? calendar.nextBusinessDay(LocalDate.ofInstant(a.createdAt(), ZoneOffset.UTC))
                    : LocalDate.ofInstant(plan.effectiveAt(), ZoneOffset.UTC);
            return new SettlementLine(
                    null,
                    lines.size() + 1,
                    a.balanceTransactionId(),
                    a.payoutId(),
                    plan == null ? null : plan.effectiveAt(),
                    a.category(),
                    a.paymentId(),
                    a.orderId(),
                    a.grossMinor(),
                    a.feeMinor(),
                    Math.subtractExact(a.grossMinor(), a.feeMinor()),
                    a.createdAt(),
                    availableOn,
                    a.description(),
                    null,
                    a.relatedPayoutId());
        }
    }
}
