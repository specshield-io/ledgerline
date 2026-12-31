package com.specshield.ledgerline.domain.recon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class Bai2WriterTest {

    @Test
    @DisplayName("writing the parsed fixture reproduces it byte for byte")
    void byteExactRoundTrip() {
        BankStatement parsed = Bai2Parser.parse(ReconFixtures.bai2());
        assertThat(Bai2Writer.write(parsed, Bai2Options.DEFAULT)).isEqualTo(ReconFixtures.bai2());
    }

    @Test
    @DisplayName("slashAfterText ends 16 and 88 records with a slash, and the result parses back to the same statement")
    void slashAfterText() {
        BankStatement parsed = Bai2Parser.parse(ReconFixtures.bai2());
        String withSlash = Bai2Writer.write(parsed, new Bai2Options(true, 80));

        assertThat(withSlash)
                .contains("16,165,218437,0,P0000001,PO-7F3A9C21,MOCKPAY TRANSFER PO-7F3A9C21 LEDGERLINE DEMO/\n")
                .contains("88,TRACE 000000010000001/\n")
                .contains("16,698,3500,0,S0000003,,MONTHLY SERVICE FEE/\n");
        assertThat(Bai2Parser.parse(withSlash)).isEqualTo(parsed);
    }

    @Test
    @DisplayName("the physical record length is written into the 01 record only")
    void physicalRecordLength() {
        BankStatement parsed = Bai2Parser.parse(ReconFixtures.bai2());
        assertThat(Bai2Writer.write(parsed, new Bai2Options(false, 120)))
                .startsWith("01,SYNTHBK1,LEDGERLN,261228,0615,001,120,,2/\n");
        assertThatThrownBy(() -> new Bai2Options(false, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new Bai2Options(false, 1).physicalRecordLength()).isEqualTo(1);
        assertThat(Bai2Options.DEFAULT).isEqualTo(new Bai2Options(false, 80));
    }

    @Test
    @DisplayName(
            "an empty day writes zero summaries, optional header fields stay empty, negative balances keep their sign")
    void emptyDay() {
        BankStatement empty = new BankStatement(
                BankFormat.BAI2,
                "SYNTHBK1",
                "LEDGERLN",
                null,
                null,
                "002",
                "000123456789",
                LocalDate.parse("2026-12-26"),
                null,
                null,
                -123,
                -123,
                List.of());

        String bai2 = Bai2Writer.write(empty, Bai2Options.DEFAULT);

        assertThat(bai2).isEqualTo("""
                        01,SYNTHBK1,LEDGERLN,,,002,80,,2/
                        02,LEDGERLN,SYNTHBK1,,261226,,USD,/
                        03,000123456789,USD,010,-123,,,015,-123,,,100,0,0,,400,0,0,/
                        49,-246,2/
                        98,-246,1,4/
                        99,-246,1,6/
                        """);
    }
}
