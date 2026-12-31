package com.specshield.ledgerline.domain.recon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class BankCsvTest {

    static final String FIXTURE = ReconFixtures.bankCsv();
    static final String ACCOUNT = "000123456789";
    static final LocalDate DAY = LocalDate.parse("2026-12-24");

    static BankStatement parse(String csv) {
        return BankCsvParser.parse(csv, ACCOUNT, DAY);
    }

    @Test
    @DisplayName("parses the fixture: opening from the first row, closing from the last, signed amounts as directions")
    void parsesFixture() {
        BankStatement s = parse(FIXTURE);

        assertThat(s.format()).isEqualTo(BankFormat.CSV);
        assertThat(s.accountRef()).isEqualTo(ACCOUNT);
        assertThat(s.asOfDate()).isEqualTo(DAY);
        assertThat(s.openingLedgerMinor()).isEqualTo(1_500_000);
        assertThat(s.closingLedgerMinor()).isEqualTo(1_739_937);
        assertThat(s.senderId()).isNull();
        assertThat(s.groupStatus()).isNull();
        assertThat(s.lines()).hasSize(3);
        BankStatementLine first = s.lines().getFirst();
        assertThat(first.lineNo()).isEqualTo(1);
        assertThat(first.typeCode()).isEqualTo("165");
        assertThat(first.direction()).isEqualTo(Direction.CREDIT);
        assertThat(first.amountMinor()).isEqualTo(218_437);
        assertThat(first.bankRef()).isEqualTo("P0000001");
        assertThat(first.customerRef()).isEqualTo("PO-7F3A9C21");
        assertThat(first.text()).isEqualTo("MOCKPAY TRANSFER PO-7F3A9C21 LEDGERLINE DEMO");
        assertThat(s.lines().get(1).customerRef()).isNull();
        assertThat(s.lines().get(2).direction()).isEqualTo(Direction.DEBIT);
        assertThat(s.lines().get(2).amountMinor()).isEqualTo(3_500);
    }

    @Test
    @DisplayName("writing the parsed fixture reproduces it byte for byte")
    void roundTrip() {
        assertThat(BankCsvWriter.write(parse(FIXTURE))).isEqualTo(FIXTURE);
    }

    @Test
    @DisplayName("the CSV and BAI2 fixtures describe the same balances and lines")
    void agreesWithBai2() {
        BankStatement csv = parse(FIXTURE);
        BankStatement bai2 = Bai2Parser.parse(ReconFixtures.bai2());
        assertThat(csv.openingLedgerMinor()).isEqualTo(bai2.openingLedgerMinor());
        assertThat(csv.closingLedgerMinor()).isEqualTo(bai2.closingLedgerMinor());
        String written = BankCsvWriter.write(bai2);
        assertThat(written)
                .contains(",MOCKPAY TRANSFER PO-7F3A9C21 LEDGERLINE DEMO TRACE 000000010000001,2184.37,USD,165,");
        assertThat(parse(written).closingLedgerMinor()).isEqualTo(1_739_937);
    }

    @Test
    @DisplayName("a running balance that does not continue is rejected with its row number")
    void discontinuity() {
        String broken = FIXTURE.replace(",S0000003,,17399.37", ",S0000003,,17399.38");
        assertThatThrownBy(() -> parse(broken))
                .isInstanceOf(BankCsvFormatException.class)
                .hasMessage("row 3: running balance discontinuity: 17434.37 + -35.00 is not 17399.38");
    }

    @Test
    @DisplayName("bad headers, columns, currencies, amounts, dates and type codes are rejected with their row")
    void rejects() {
        assertThatThrownBy(() -> parse("Date,Amount\n")).hasMessage("row 0: unknown header");
        assertThatThrownBy(() -> parse("")).hasMessage("row 0: unknown header");
        assertThatThrownBy(() -> parse(BankCsvWriter.HEADER + "\n")).hasMessageContaining("has no rows");
        assertThatThrownBy(() -> parse(FIXTURE.replace(",250.00,USD,", ",250.00,EUR,")))
                .hasMessageContaining("row 2: currency must be USD");
        assertThatThrownBy(() -> parse(FIXTURE.replace(",250.00,USD,142,", ",250.00,USD,")))
                .hasMessageContaining("row 2: expected 9 columns, found 8");
        assertThatThrownBy(() -> parse(FIXTURE.replace(",250.00,USD,142,", ",250.00,USD,698,")))
                .hasMessageContaining("row 2: type 698 is a DEBIT but the amount is 250.00");
        assertThatThrownBy(() -> parse(FIXTURE.replace(",-35.00,USD,698,", ",-35.00,USD,142,")))
                .hasMessageContaining("row 3: type 142 is a CREDIT");
        assertThatThrownBy(() -> parse(
                        FIXTURE.replace(",250.00,USD,142,A0000002,,17434.37", ",0.00,USD,142,A0000002,,17184.37")))
                .hasMessage("row 2: type 142 is a CREDIT but the amount is 0.00");
        assertThatThrownBy(() -> parse(FIXTURE.replace("12/24/2026,12/24/2026,ACH", "2026-12-24,12/24/2026,ACH")))
                .isInstanceOf(BankCsvFormatException.class)
                .hasMessageStartingWith("row 2: ");
        assertThatThrownBy(() -> parse(FIXTURE.replace("12/24/2026,ACH", "13/24/2026,ACH")))
                .hasMessageStartingWith("row 2: ");
    }

    @Test
    @DisplayName("a single row is enough: opening is its running balance minus its amount")
    void singleRow() {
        String one = BankCsvWriter.HEADER + "\n12/24/2026,12/24/2026,FEE,-1.00,USD,698,S1,,9.00\n";
        BankStatement s = parse(one);
        assertThat(s.openingLedgerMinor()).isEqualTo(1_000);
        assertThat(s.closingLedgerMinor()).isEqualTo(900);
        assertThat(BankCsvWriter.write(s)).isEqualTo(one);
    }

    @Test
    @DisplayName("descriptions with commas are quoted and read back")
    void quotedDescription() {
        String withComma = FIXTURE.replace("ACH CREDIT SYNTHETIC CUSTOMER CO", "\"ACH CREDIT, SYNTHETIC CUSTOMER CO\"");
        BankStatement s = parse(withComma);
        assertThat(s.lines().get(1).text()).isEqualTo("ACH CREDIT, SYNTHETIC CUSTOMER CO");
        assertThat(BankCsvWriter.write(s)).isEqualTo(withComma);
    }
}
