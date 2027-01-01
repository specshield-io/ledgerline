package com.specshield.ledgerline.domain.recon;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Writes and parses MockPay's synthetic settlement files (ADR 0007, D6a and D6b): the itemized CSV, modelled on Stripe's
 * itemized payout reconciliation report, and the balance summary CSV. Deterministic: the same lines always give the
 * same bytes. Instants are ISO-8601 UTC, amounts signed decimals with 2 places, currency {@code usd}.
 */
public final class MockPaySettlementCsv {

    public static final String ITEMIZED_HEADER =
            "automatic_payout_id,automatic_payout_effective_at,balance_transaction_id,"
                    + "created_utc,available_on_utc,reporting_category,payment_id,order_id,currency,gross,fee,net,description,"
                    + "trace_id,related_payout_id";
    public static final String BALANCE_HEADER = "category,currency,description,net_amount";

    private static final int ITEMIZED_COLUMNS = 15;
    private static final String CURRENCY = "usd";

    private MockPaySettlementCsv() {}

    public static String writeItemized(List<SettlementLine> lines) {
        StringBuilder sb = new StringBuilder(ITEMIZED_HEADER).append('\n');
        for (SettlementLine l : lines) {
            sb.append(Csv.row(
                    l.payoutId(),
                    l.payoutEffectiveAt() == null ? null : l.payoutEffectiveAt().toString(),
                    l.balanceTransactionId(),
                    l.createdAt().toString(),
                    l.availableOn().toString(),
                    l.category().wire(),
                    l.paymentId(),
                    l.orderId() == null ? null : l.orderId().toString(),
                    CURRENCY,
                    MinorUnits.format(l.grossMinor()),
                    MinorUnits.format(l.feeMinor()),
                    MinorUnits.format(l.netMinor()),
                    l.description(),
                    l.traceId(),
                    l.relatedPayoutId()));
        }
        return sb.toString();
    }

    public static String writeBalance(SettlementBalanceSummary summary, LocalDate start, LocalDate end) {
        return BALANCE_HEADER
                + '\n'
                + Csv.row(
                        "starting_balance",
                        CURRENCY,
                        "Starting balance (" + start + ")",
                        MinorUnits.format(summary.startingMinor()))
                + Csv.row("activity", CURRENCY, "Activity", MinorUnits.format(summary.activityMinor()))
                + Csv.row("payouts", CURRENCY, "Total payouts", MinorUnits.format(summary.payoutsMinor()))
                + Csv.row(
                        "ending_balance",
                        CURRENCY,
                        "Ending balance (" + end + ")",
                        MinorUnits.format(summary.endingMinor()));
    }

    /** @throws SettlementFormatException naming the file and line of the first problem */
    public static SettlementFile parse(
            String processorAccountId, LocalDate businessDate, String fileName, String itemized, String balance) {
        return new SettlementFile(
                processorAccountId,
                businessDate,
                fileName,
                parseItemized(fileName, itemized),
                parseBalance(fileName, balance));
    }

    private static List<SettlementLine> parseItemized(String fileName, String content) {
        List<String> rows = Csv.lines(content);
        if (rows.isEmpty() || !rows.getFirst().equals(ITEMIZED_HEADER)) {
            throw new SettlementFormatException(fileName + " line 1: unknown header");
        }
        List<SettlementLine> lines = new ArrayList<>();
        for (int i = 1; i < rows.size(); i++) {
            int lineNo = i + 1;
            try {
                List<String> f = Csv.split(rows.get(i));
                if (f.size() != ITEMIZED_COLUMNS) {
                    throw new IllegalArgumentException("expected " + ITEMIZED_COLUMNS + " columns, found " + f.size());
                }
                if (!CURRENCY.equalsIgnoreCase(f.get(8))) {
                    throw new IllegalArgumentException("currency must be usd, was " + f.get(8));
                }
                lines.add(new SettlementLine(
                        null,
                        i,
                        f.get(2),
                        Csv.emptyToNull(f.get(0)),
                        f.get(1).isEmpty() ? null : Instant.parse(f.get(1)),
                        ReportingCategory.fromWire(f.get(5)),
                        Csv.emptyToNull(f.get(6)),
                        f.get(7).isEmpty() ? null : UUID.fromString(f.get(7)),
                        MinorUnits.parse(f.get(9)),
                        MinorUnits.parse(f.get(10)),
                        MinorUnits.parse(f.get(11)),
                        Instant.parse(f.get(3)),
                        LocalDate.parse(f.get(4)),
                        f.get(12),
                        Csv.emptyToNull(f.get(13)),
                        Csv.emptyToNull(f.get(14))));
            } catch (IllegalArgumentException | ArithmeticException | DateTimeParseException e) {
                throw new SettlementFormatException(fileName + " line " + lineNo + ": " + e.getMessage());
            }
        }
        return lines;
    }

    private static SettlementBalanceSummary parseBalance(String fileName, String content) {
        String name = "balance summary for " + fileName;
        List<String> rows = Csv.lines(content);
        if (rows.isEmpty() || !rows.getFirst().equals(BALANCE_HEADER)) {
            throw new SettlementFormatException(name + " line 1: unknown header");
        }
        List<String> expected = List.of("starting_balance", "activity", "payouts", "ending_balance");
        if (rows.size() != expected.size() + 1) {
            throw new SettlementFormatException(
                    name + ": expected " + expected.size() + " rows, found " + (rows.size() - 1));
        }
        long[] amounts = new long[expected.size()];
        for (int i = 0; i < expected.size(); i++) {
            int lineNo = i + 2;
            try {
                List<String> f = Csv.split(rows.get(i + 1));
                if (f.size() != 4) {
                    throw new IllegalArgumentException("expected 4 columns, found " + f.size());
                }
                if (!f.get(0).equals(expected.get(i))) {
                    throw new IllegalArgumentException("expected category " + expected.get(i) + ", found " + f.get(0));
                }
                if (!CURRENCY.equalsIgnoreCase(f.get(1))) {
                    throw new IllegalArgumentException("currency must be usd, was " + f.get(1));
                }
                amounts[i] = MinorUnits.parse(f.get(3));
            } catch (IllegalArgumentException | ArithmeticException e) {
                throw new SettlementFormatException(name + " line " + lineNo + ": " + e.getMessage());
            }
        }
        try {
            return new SettlementBalanceSummary(amounts[0], amounts[1], amounts[2], amounts[3]);
        } catch (IllegalArgumentException e) {
            throw new SettlementFormatException(name + " lines 2-5: balance identity broken: " + e.getMessage());
        }
    }
}
