package com.specshield.ledgerline.domain.recon;

import static com.specshield.ledgerline.domain.recon.ReconFixtures.ACCOUNT;
import static com.specshield.ledgerline.domain.recon.ReconFixtures.BALANCE_FILE;
import static com.specshield.ledgerline.domain.recon.ReconFixtures.DAY;
import static com.specshield.ledgerline.domain.recon.ReconFixtures.SETTLEMENT_FILE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class MockPaySettlementCsvTest {

    static SettlementFile parse(String itemized, String balance) {
        return MockPaySettlementCsv.parse(ACCOUNT, DAY, SETTLEMENT_FILE, itemized, balance);
    }

    @Test
    @DisplayName("the committed settlement fixtures are exactly what the writer produces")
    void fixtureIsWriterOutput() {
        assertThat(MockPaySettlementCsv.writeItemized(ReconFixtures.settlementLines()))
                .isEqualTo(ReconFixtures.settlementCsv());
        assertThat(MockPaySettlementCsv.writeBalance(ReconFixtures.balance(), DAY, DAY))
                .isEqualTo(ReconFixtures.balanceCsv());
    }

    @Test
    @DisplayName("parsing the fixture returns the lines and summary it was written from")
    void roundTrip() {
        SettlementFile file = parse(ReconFixtures.settlementCsv(), ReconFixtures.balanceCsv());

        assertThat(file.processorAccountId()).isEqualTo(ACCOUNT);
        assertThat(file.businessDate()).isEqualTo(DAY);
        assertThat(file.fileName()).isEqualTo(SETTLEMENT_FILE);
        assertThat(file.lines()).isEqualTo(ReconFixtures.settlementLines());
        assertThat(file.summary()).isEqualTo(ReconFixtures.balance());
        assertThat(file.lines().get(4).traceId()).isEqualTo("000000010000001");
        assertThat(file.lines().get(3).netMinor()).isEqualTo(-2000);
    }

    @Test
    @DisplayName("unsettled rows, quoted descriptions and related payouts survive a round trip")
    void quotingAndEmptyFields() {
        SettlementLine unsettled = new SettlementLine(
                null,
                1,
                "txn_x1",
                null,
                null,
                ReportingCategory.FEE,
                null,
                null,
                -150,
                0,
                -150,
                Instant.parse("2026-12-23T23:10:00Z"),
                DAY,
                "Fee, \"adjusted\"",
                null,
                null);
        SettlementLine reversal = new SettlementLine(
                null,
                2,
                "txn_x2",
                "po_aaaaaaaa0000",
                Instant.parse("2026-12-24T00:00:00Z"),
                ReportingCategory.PAYOUT_REVERSAL,
                null,
                null,
                500,
                0,
                500,
                Instant.parse("2026-12-24T00:00:00Z"),
                DAY,
                "Failed payout",
                null,
                "po_bbbbbbbb0000");
        String csv = MockPaySettlementCsv.writeItemized(List.of(unsettled, reversal));

        assertThat(csv).contains(",\"Fee, \"\"adjusted\"\"\",");
        assertThat(parse(csv, ReconFixtures.balanceCsv()).lines()).containsExactly(unsettled, reversal);
    }

    @Test
    @DisplayName("an unknown header is rejected on line 1, for either file")
    void unknownHeader() {
        assertThatThrownBy(() -> parse("id,amount\n", ReconFixtures.balanceCsv()))
                .isInstanceOf(SettlementFormatException.class)
                .hasMessage(SETTLEMENT_FILE + " line 1: unknown header");
        assertThatThrownBy(() -> parse("", ReconFixtures.balanceCsv())).isInstanceOf(SettlementFormatException.class);
        assertThatThrownBy(() -> parse(ReconFixtures.settlementCsv(), "category,amount\n"))
                .isInstanceOf(SettlementFormatException.class)
                .hasMessageContaining("line 1: unknown header");
        assertThatThrownBy(() -> parse(ReconFixtures.settlementCsv(), ""))
                .isInstanceOf(SettlementFormatException.class);
    }

    @Test
    @DisplayName("a row with the wrong column count, currency, amount or net names its line")
    void badRows() {
        String header = MockPaySettlementCsv.ITEMIZED_HEADER + "\n";
        String good = ReconFixtures.settlementCsv().lines().toList().get(1);
        assertThatThrownBy(() -> parse(header + good + "\n" + good + ",extra\n", ReconFixtures.balanceCsv()))
                .isInstanceOf(SettlementFormatException.class)
                .hasMessage(SETTLEMENT_FILE + " line 3: expected 15 columns, found 16");
        assertThatThrownBy(() -> parse(header + good.replace(",usd,", ",eur,"), ReconFixtures.balanceCsv()))
                .hasMessageContaining("line 2: currency must be usd");
        assertThatThrownBy(() -> parse(header + good.replace(",48.24,", ",48.25,"), ReconFixtures.balanceCsv()))
                .hasMessageContaining("line 2: net 4825 must equal gross 4999 - fee 175");
        assertThatThrownBy(() -> parse(header + good.replace(",49.99,", ",49.999,"), ReconFixtures.balanceCsv()))
                .hasMessageContaining("line 2: more than 2 decimal places");
        assertThatThrownBy(() -> parse(header + good.replace(",charge,", ",bonus,"), ReconFixtures.balanceCsv()))
                .hasMessageContaining("unknown reporting_category: bonus");
        assertThatThrownBy(() ->
                        parse(header + good.replace("2026-12-23T14:05:00Z", "yesterday"), ReconFixtures.balanceCsv()))
                .isInstanceOf(SettlementFormatException.class)
                .hasMessageContaining("line 2");
        assertThat(parse(header + good.replace(",usd,", ",USD,"), ReconFixtures.balanceCsv())
                        .lines())
                .hasSize(1);
    }

    @Test
    @DisplayName("a balance summary whose identity does not hold is rejected")
    void brokenIdentity() {
        String broken = ReconFixtures.balanceCsv()
                .replace(
                        "ending_balance,usd,Ending balance (2026-12-24),0.00",
                        "ending_balance,usd,Ending balance (2026-12-24),0.01");
        assertThatThrownBy(() -> parse(ReconFixtures.settlementCsv(), broken))
                .isInstanceOf(SettlementFormatException.class)
                .hasMessageContaining("balance summary for " + SETTLEMENT_FILE + " lines 2-5: balance identity broken");
        assertThatThrownBy(() -> new SettlementBalanceSummary(0, 1, 0, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new SettlementBalanceSummary(100, -40, 50, 10).endingMinor()).isEqualTo(10);
    }

    @Test
    @DisplayName("balance rows must be the four categories in order, in usd, with 4 columns")
    void badBalanceRows() {
        String b = ReconFixtures.balanceCsv();
        assertThatThrownBy(() -> parse(ReconFixtures.settlementCsv(), b.replace("activity,usd", "fees,usd")))
                .hasMessageContaining("line 3: expected category activity, found fees");
        assertThatThrownBy(() -> parse(ReconFixtures.settlementCsv(), b.replace("payouts,usd", "payouts,eur")))
                .hasMessageContaining("line 4: currency must be usd");
        assertThatThrownBy(() -> parse(ReconFixtures.settlementCsv(), b.replace("Activity,168.43", "Activity")))
                .hasMessageContaining("line 3: expected 4 columns, found 3");
        assertThatThrownBy(() -> parse(ReconFixtures.settlementCsv(), b + "extra,usd,Extra,0.00\n"))
                .hasMessageContaining("expected 4 rows, found 5");
        assertThatThrownBy(() -> parse(ReconFixtures.settlementCsv(), b.replace("Activity,168.43", "Activity,x")))
                .hasMessageContaining("line 3: not a decimal amount");
        assertThat(BALANCE_FILE).startsWith("mockpay_balance_");
    }

    @Test
    @DisplayName("the CSV reader rejects stray and unterminated quotes")
    void quotes() {
        assertThat(Csv.split("a,\"b,c\",d")).containsExactly("a", "b,c", "d");
        assertThat(Csv.split("\"\"")).containsExactly("");
        assertThat(Csv.split("a,")).containsExactly("a", "");
        assertThatThrownBy(() -> Csv.split("a,\"b")).hasMessage("unterminated quote");
        assertThatThrownBy(() -> Csv.split("a,b\"c")).hasMessageContaining("misplaced quote");
        assertThatThrownBy(() -> Csv.split("\"a\"b")).hasMessageContaining("misplaced quote");
        assertThat(Csv.field(null)).isEmpty();
        assertThat(Csv.field("plain")).isEqualTo("plain");
        assertThat(Csv.field(",a")).isEqualTo("\",a\"");
        assertThat(Csv.field("a,")).isEqualTo("\"a,\"");
        assertThat(Csv.field("\"a")).isEqualTo("\"\"\"a\"");
        assertThat(Csv.field("a\"")).isEqualTo("\"a\"\"\"");
        assertThatThrownBy(() -> Csv.split("ab,c\"d")).hasMessage("misplaced quote at column 5");
        assertThat(Csv.lines("a\r\nb\r\n")).containsExactly("a", "b");
        assertThat(Csv.lines("a\nb")).containsExactly("a", "b");
    }

    @Test
    @DisplayName("a settlement line needs net = gross - fee, a positive line number and its required fields")
    void lineValidation() {
        SettlementLine ok = ReconFixtures.charge(1, "2026-12-23T14:05:00Z", 4999, 175);
        assertThat(ok.netMinor()).isEqualTo(4824);
        assertThatThrownBy(() -> new SettlementLine(
                        null,
                        0,
                        "t",
                        null,
                        null,
                        ReportingCategory.FEE,
                        null,
                        null,
                        1,
                        0,
                        1,
                        Instant.EPOCH,
                        DAY,
                        "",
                        null,
                        null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SettlementLine(
                        null,
                        1,
                        null,
                        null,
                        null,
                        ReportingCategory.FEE,
                        null,
                        null,
                        1,
                        0,
                        1,
                        Instant.EPOCH,
                        DAY,
                        "",
                        null,
                        null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new SettlementLine(
                        null,
                        1,
                        "t",
                        null,
                        null,
                        ReportingCategory.FEE,
                        null,
                        null,
                        1,
                        1,
                        1,
                        Instant.EPOCH,
                        DAY,
                        "",
                        null,
                        null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new SettlementLine(
                                null,
                                1,
                                "t",
                                null,
                                Instant.parse("2026-12-24T00:00:00.123456789Z"),
                                ReportingCategory.FEE,
                                null,
                                null,
                                1,
                                0,
                                1,
                                Instant.parse("2026-12-24T00:00:00.123456789Z"),
                                DAY,
                                "",
                                null,
                                null)
                        .createdAt())
                .isEqualTo(Instant.parse("2026-12-24T00:00:00.123456Z"));
    }

    @Test
    @DisplayName("reporting categories map to and from their wire names")
    void categories() {
        for (ReportingCategory c : ReportingCategory.values()) {
            assertThat(ReportingCategory.fromWire(c.wire())).isSameAs(c);
        }
        assertThat(ReportingCategory.PAYOUT_REVERSAL.wire()).isEqualTo("payout_reversal");
        assertThatThrownBy(() -> ReportingCategory.fromWire("CHARGE")).isInstanceOf(IllegalArgumentException.class);
    }
}
