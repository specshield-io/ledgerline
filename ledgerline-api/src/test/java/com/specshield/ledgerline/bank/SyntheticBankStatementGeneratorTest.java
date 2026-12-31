package com.specshield.ledgerline.bank;

import static com.specshield.ledgerline.ReconSamples.ACCOUNT;
import static com.specshield.ledgerline.ReconSamples.BANK_ACCOUNT;
import static com.specshield.ledgerline.ReconSamples.DAY;
import static org.assertj.core.api.Assertions.assertThat;

import com.specshield.ledgerline.ReconSamples;
import com.specshield.ledgerline.application.BankStatementSource.BankActivity;
import com.specshield.ledgerline.application.BankStatementSource.BankStatementRequest;
import com.specshield.ledgerline.application.BankStatementSource.GeneratedBankStatement;
import com.specshield.ledgerline.domain.recon.Bai2Parser;
import com.specshield.ledgerline.domain.recon.BankFormat;
import com.specshield.ledgerline.domain.recon.BankStatement;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class SyntheticBankStatementGeneratorTest {

    final SyntheticBankStatementGenerator generator = new SyntheticBankStatementGenerator(ReconSamples.calendar());

    @Test
    @DisplayName("the BAI2 statement is the committed fixture, created at 06:15 on the next business day")
    void bai2() {
        GeneratedBankStatement g =
                generator.generate(ReconSamples.exampleStatement(ACCOUNT, BankFormat.BAI2, null, true));

        assertThat(g.fileName()).isEqualTo("synthetic_bank_000123456789_20261224.bai2");
        assertThat(g.format()).isEqualTo(BankFormat.BAI2);
        assertThat(g.content()).isEqualTo(ReconSamples.resource("bai2/synthetic-2026-12-24.bai2"));
        BankStatement s = Bai2Parser.parse(g.content());
        assertThat(s.senderId()).isEqualTo("SYNTHBK1");
        assertThat(s.receiverId()).isEqualTo("LEDGERLN");
        // 2026-12-25 is a holiday, then a weekend.
        assertThat(s.creationDate()).isEqualTo(LocalDate.parse("2026-12-28"));
        assertThat(s.creationTime()).hasToString("06:15");
        assertThat(s.fileId()).isEqualTo("001");
        assertThat(s.groupStatus()).isEqualTo(1);
        assertThat(s.asOfModifier()).isEqualTo(2);
        assertThat(s.closingLedgerMinor()).isEqualTo(1_500_000 + 218_437 + 25_000 - 3_500);
    }

    @Test
    @DisplayName("a correction has group status 3 and its own file name")
    void correction() {
        GeneratedBankStatement g = generator.generate(ReconSamples.exampleStatement(ACCOUNT, BankFormat.BAI2, 3, true));

        assertThat(g.fileName()).isEqualTo("synthetic_bank_000123456789_20261224_correction.bai2");
        assertThat(Bai2Parser.parse(g.content()).groupStatus()).isEqualTo(3);
    }

    @Test
    @DisplayName("the CSV statement is the committed fixture, with the full text as the description")
    void csv() {
        GeneratedBankStatement g = generator.generate(ReconSamples.exampleStatement(ACCOUNT, BankFormat.CSV, 3, false));

        assertThat(g.fileName()).isEqualTo("synthetic_bank_000123456789_20261224.csv");
        assertThat(g.format()).isEqualTo(BankFormat.CSV);
        assertThat(g.content()).isEqualTo(ReconSamples.resource("csv/synthetic_bank_000123456789_20261224.csv"));

        BankStatementRequest withContinuation = new BankStatementRequest(
                ACCOUNT,
                BANK_ACCOUNT,
                DAY,
                BankFormat.CSV,
                0,
                null,
                List.of(new BankActivity("699", 100, DAY, "X0000001", null, "SYNTHETIC DEBIT", List.of("PART 2"))));
        assertThat(generator.generate(withContinuation).content())
                .endsWith("12/24/2026,12/24/2026,SYNTHETIC DEBIT PART 2,-1.00,USD,699,X0000001,,-1.00\n");
    }
}
