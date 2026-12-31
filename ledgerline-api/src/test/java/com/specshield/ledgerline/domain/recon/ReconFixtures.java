package com.specshield.ledgerline.domain.recon;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** The committed synthetic recon fixtures (src/test/resources/recon) and the data the MockPay one is written from. */
final class ReconFixtures {

    static final String ACCOUNT = "mp_acct_7f3a9c21";
    static final LocalDate DAY = LocalDate.parse("2026-12-24");
    static final String PAYOUT_ID = "po_7f3a9c21d0e4b8a1c2d3e4f5";
    static final Instant PAYOUT_AT = Instant.parse("2026-12-24T00:00:00Z");
    static final String SETTLEMENT_FILE = "mockpay_settlement_mp_acct_7f3a9c21_20261224.csv";
    static final String BALANCE_FILE = "mockpay_balance_mp_acct_7f3a9c21_20261224.csv";
    static final BusinessCalendar CALENDAR =
            new BusinessCalendar(Set.of(LocalDate.parse("2026-12-25"), LocalDate.parse("2027-01-01")));
    static final LocalTime BANK_CUTOFF = LocalTime.of(21, 0);

    private ReconFixtures() {}

    static String resource(String path) {
        try (InputStream in = ReconFixtures.class.getResourceAsStream("/recon/" + path)) {
            if (in == null) {
                throw new IllegalStateException("missing fixture " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static String bai2() {
        return resource("bai2/synthetic-2026-12-24.bai2");
    }

    static String bankCsv() {
        return resource("csv/synthetic_bank_000123456789_20261224.csv");
    }

    static String settlementCsv() {
        return resource("mockpay/" + SETTLEMENT_FILE);
    }

    static String balanceCsv() {
        return resource("mockpay/" + BALANCE_FILE);
    }

    private static String n(int i) {
        return "7f3a9c21000000000000000" + i;
    }

    static SettlementLine charge(int i, String created, long gross, long fee) {
        return new SettlementLine(
                null,
                i,
                "txn_" + n(i),
                PAYOUT_ID,
                PAYOUT_AT,
                ReportingCategory.CHARGE,
                "mp_" + n(i),
                UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-7f3a9c21000" + i),
                gross,
                fee,
                gross - fee,
                Instant.parse(created),
                DAY,
                "Ledgerline demo order",
                null,
                null);
    }

    /** The lines the committed settlement fixture was written from: 3 charges, 1 refund and the payout row. */
    static List<SettlementLine> settlementLines() {
        return List.of(
                charge(1, "2026-12-23T14:05:00Z", 4999, 175),
                charge(2, "2026-12-23T16:40:00Z", 2500, 103),
                charge(3, "2026-12-23T19:12:00Z", 12000, 378),
                new SettlementLine(
                        null,
                        4,
                        "txn_" + n(4),
                        PAYOUT_ID,
                        PAYOUT_AT,
                        ReportingCategory.REFUND,
                        "mp_" + n(1),
                        UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-7f3a9c210001"),
                        -2000,
                        0,
                        -2000,
                        Instant.parse("2026-12-23T21:30:00Z"),
                        DAY,
                        "Refund for Ledgerline demo order",
                        null,
                        null),
                payoutRow(5, PAYOUT_ID, -16843, PAYOUT_AT));
    }

    static SettlementLine payoutRow(int lineNo, String payoutId, long net, Instant effectiveAt) {
        return new SettlementLine(
                null,
                lineNo,
                "txn_" + n(lineNo),
                payoutId,
                effectiveAt,
                ReportingCategory.PAYOUT,
                null,
                null,
                net,
                0,
                net,
                effectiveAt,
                DAY,
                "MOCKPAY PAYOUT",
                "000000010000001",
                null);
    }

    static SettlementBalanceSummary balance() {
        return new SettlementBalanceSummary(0, 16843, 16843, 0);
    }
}
