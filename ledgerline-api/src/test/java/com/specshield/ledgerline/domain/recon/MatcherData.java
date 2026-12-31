package com.specshield.ledgerline.domain.recon;

import com.specshield.ledgerline.domain.ledger.EntryType;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * A mutable synthetic reconciliation day for matcher tests: the example of ADR 0007 (3 charges and 1 refund settled by
 * one payout of 168.43, deposited at SYNTHETIC BANK), which every test then breaks in one way.
 */
final class MatcherData {

    static final LocalDate DAY = LocalDate.parse("2026-12-24");
    static final String ACCOUNT = "mp_acct_7f3a9c21";
    static final String PAYOUT = "po_7f3a9c21d0e4b8a1c2d3e4f5";
    static final String TOKEN = "PO-7F3A9C21";
    static final String TRACE = "000000010000001";
    static final Instant PAYOUT_AT = Instant.parse("2026-12-24T00:00:00Z");
    static final BusinessCalendar CALENDAR =
            new BusinessCalendar(Set.of(LocalDate.parse("2026-12-25"), LocalDate.parse("2027-01-01")));
    static final ReconPolicy POLICY = new ReconPolicy(2, 1_000_000, LocalTime.of(22, 0));

    final List<LedgerItem> ledger = new ArrayList<>();
    final List<SettlementLine> lines = new ArrayList<>();
    final List<SettlementPayout> payouts = new ArrayList<>();
    final List<BankStatementLine> bank = new ArrayList<>();
    final Set<String> matchedPayouts = new java.util.HashSet<>();
    final Set<Long> consumedLines = new java.util.HashSet<>();
    LocalDate statementAsOf = DAY;
    private long nextLineId = 1;

    static UUID entry(int n) {
        return UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-0000000000" + String.format("%02d", n));
    }

    static String payment(int n) {
        return "mp_7f3a9c21000000000000000" + n;
    }

    /** The clean example: everything matches. */
    static MatcherData clean() {
        MatcherData d = new MatcherData();
        d.charge(1, "2026-12-23T14:05:00Z", 4999, 175);
        d.charge(2, "2026-12-23T16:40:00Z", 2500, 103);
        d.charge(3, "2026-12-23T19:12:00Z", 12000, 378);
        d.refund(4, 1, "2026-12-23T21:30:00Z", 2000);
        d.payout(PAYOUT, PAYOUT_AT, TRACE);
        d.credit("165", 16843, DAY, TOKEN, "MOCKPAY TRANSFER " + TOKEN + " LEDGERLINE DEMO");
        return d;
    }

    /** A charge in both the ledger and the file, settled by the main payout. */
    MatcherData charge(int n, String created, long gross, long fee) {
        ledger.add(capture(n, payment(n), created, gross, fee));
        lines.add(line(n, ReportingCategory.CHARGE, payment(n), PAYOUT, gross, fee, created));
        return this;
    }

    MatcherData refund(int n, int ofPayment, String created, long amount) {
        ledger.add(new LedgerItem(
                entry(n),
                EntryType.REFUND,
                payment(ofPayment),
                null,
                null,
                -amount,
                0,
                -amount,
                Instant.parse(created)));
        lines.add(line(n, ReportingCategory.REFUND, payment(ofPayment), PAYOUT, -amount, 0, created));
        return this;
    }

    static LedgerItem capture(int n, String paymentId, String at, long gross, long fee) {
        return new LedgerItem(
                entry(n), EntryType.CAPTURE, paymentId, null, null, gross, fee, gross - fee, Instant.parse(at));
    }

    SettlementLine line(
            int n,
            ReportingCategory category,
            String paymentId,
            String payoutId,
            long gross,
            long fee,
            String created) {
        return line("txn_7f3a9c21000000000000000" + n, category, paymentId, payoutId, null, gross, fee, created);
    }

    SettlementLine line(
            String txn,
            ReportingCategory category,
            String paymentId,
            String payoutId,
            String relatedPayoutId,
            long gross,
            long fee,
            String created) {
        long id = nextLineId++;
        return new SettlementLine(
                id,
                (int) id,
                txn,
                payoutId,
                payoutId == null ? null : PAYOUT_AT,
                category,
                paymentId,
                null,
                gross,
                fee,
                gross - fee,
                Instant.parse(created),
                DAY,
                "Ledgerline demo order",
                null,
                relatedPayoutId);
    }

    /** A PAID payout for the net of the lines it settles so far, with its payout row. */
    MatcherData payout(String payoutId, Instant effectiveAt, String traceId) {
        long net = lines.stream()
                .filter(l -> payoutId.equals(l.payoutId()))
                .mapToLong(SettlementLine::netMinor)
                .sum();
        return payout(payoutId, effectiveAt, traceId, net, PayoutStatus.PAID);
    }

    MatcherData payout(String payoutId, Instant effectiveAt, String traceId, long amount, PayoutStatus status) {
        lines.add(line(
                "txn_" + payoutId.substring(3),
                ReportingCategory.PAYOUT,
                null,
                payoutId,
                null,
                -amount,
                0,
                effectiveAt.toString()));
        payouts.add(new SettlementPayout(
                payoutId,
                effectiveAt,
                SettlementPayout.expectedArrival(effectiveAt, CALENDAR, LocalTime.of(21, 0)),
                amount,
                status,
                traceId,
                SettlementPayout.referenceToken(payoutId),
                SettlementPayout.DESCRIPTOR));
        return this;
    }

    BankStatementLine credit(String type, long amount, LocalDate valueDate, String customerRef, String text) {
        return bankLine(type, Direction.CREDIT, amount, valueDate, customerRef, text);
    }

    BankStatementLine debit(String type, long amount, String text) {
        return bankLine(type, Direction.DEBIT, amount, DAY, null, text);
    }

    BankStatementLine bankLine(
            String type, Direction direction, long amount, LocalDate valueDate, String customerRef, String text) {
        int n = bank.size() + 1;
        BankStatementLine line = new BankStatementLine(
                100L + n, n, type, direction, amount, valueDate, "B000000" + n, customerRef, text, List.of());
        bank.add(line);
        return line;
    }

    ReconInput input() {
        return new ReconInput(
                ACCOUNT,
                DAY,
                statementAsOf,
                ledger,
                lines,
                payouts,
                bank,
                matchedPayouts,
                consumedLines,
                CALENDAR,
                POLICY);
    }

    ReconOutcome match() {
        return ReconMatcher.match(input());
    }
}
