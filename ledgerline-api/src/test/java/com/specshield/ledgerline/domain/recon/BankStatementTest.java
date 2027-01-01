package com.specshield.ledgerline.domain.recon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class BankStatementTest {

    static final LocalDate DAY = LocalDate.parse("2026-12-24");

    static BankStatementLine line(int n, Direction direction, long amount) {
        return new BankStatementLine(
                null,
                n,
                direction == Direction.CREDIT ? "142" : "698",
                direction,
                amount,
                DAY,
                "R" + n,
                null,
                "x",
                null);
    }

    static BankStatement statement(long opening, long closing, List<BankStatementLine> lines) {
        return new BankStatement(
                BankFormat.CSV, null, null, null, null, null, "000123456789", DAY, null, null, opening, closing, lines);
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({"100, CREDIT", "142, CREDIT", "399, CREDIT", "400, DEBIT", "698, DEBIT", "699, DEBIT"})
    @DisplayName("BAI2 detail type codes 100-399 are credits and 400-699 are debits")
    void typeCodes(String code, Direction direction) {
        assertThat(Direction.ofTypeCode(code)).isEqualTo(direction);
    }

    @ParameterizedTest
    @ValueSource(strings = {"099", "700", "010", "015", "999", "12", "1000", "abc", ""})
    @DisplayName("other type codes cannot appear on a detail record")
    void badTypeCodes(String code) {
        assertThatThrownBy(() -> Direction.ofTypeCode(code)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("directions map to and from their stored codes")
    void directionCodes() {
        assertThat(Direction.fromCode("C")).isSameAs(Direction.CREDIT);
        assertThat(Direction.fromCode("D")).isSameAs(Direction.DEBIT);
        assertThat(Direction.CREDIT.code()).isEqualTo("C");
        assertThatThrownBy(() -> Direction.fromCode("X")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Direction.ofTypeCode(null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(BankFormat.valueOf("BAI2")).isSameAs(BankFormat.BAI2);
    }

    @Test
    @DisplayName("closing must equal opening plus credits minus debits")
    void identity() {
        List<BankStatementLine> lines = List.of(line(1, Direction.CREDIT, 500), line(2, Direction.DEBIT, 200));
        BankStatement ok = statement(1000, 1300, lines);
        assertThat(ok.creditsMinor()).isEqualTo(500);
        assertThat(ok.debitsMinor()).isEqualTo(200);
        assertThat(ok.creditCount()).isEqualTo(1);
        assertThat(ok.debitCount()).isEqualTo(1);
        assertThatThrownBy(() -> statement(1000, 1301, lines))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("closing is 1301");
        assertThatThrownBy(() -> statement(1000, 1299, lines)).isInstanceOf(IllegalArgumentException.class);
        assertThat(statement(-50, -50, List.of()).lines()).isEmpty();
    }

    @Test
    @DisplayName("lines are copied defensively and need a positive amount and line number")
    void lineValidation() {
        List<BankStatementLine> lines = new ArrayList<>(List.of(line(1, Direction.CREDIT, 1)));
        BankStatement s = statement(0, 1, lines);
        lines.clear();
        assertThat(s.lines()).hasSize(1);
        assertThatThrownBy(() -> line(1, Direction.CREDIT, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> line(1, Direction.CREDIT, -1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> line(0, Direction.CREDIT, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThat(line(1, Direction.CREDIT, 1).continuations()).isEmpty();
        assertThat(line(1, Direction.DEBIT, 7).signedAmountMinor()).isEqualTo(-7);
        assertThat(line(1, Direction.CREDIT, 7).signedAmountMinor()).isEqualTo(7);
        BankStatementLine withMore =
                new BankStatementLine(null, 1, "142", Direction.CREDIT, 1, DAY, "R", null, "", List.of("A", "B"));
        assertThat(withMore.fullText()).isEqualTo("A B");
    }
}
