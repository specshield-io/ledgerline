package com.specshield.ledgerline.domain.recon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import net.jqwik.api.ForAll;
import net.jqwik.api.Label;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.LongRange;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class MinorUnitsTest {

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({
        "-20.00, -2000",
        "49.99, 4999",
        "0.5, 50",
        "12, 1200",
        "0.05, 5",
        "+3.10, 310",
        "-0.01, -1",
        "0, 0",
        "' 7.25 ', 725",
        "1234567.89, 123456789"
    })
    @DisplayName("parses signed decimals into cents with integer arithmetic")
    void parse(String decimal, long cents) {
        assertThat(MinorUnits.parse(decimal)).isEqualTo(cents);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "1.234", "1.", ".5", "-", "+", "1,00", "1.2a", "abc", "--1", "1e3"})
    @DisplayName("rejects blank values, more than 2 decimals and anything that is not a plain decimal")
    void rejects(String decimal) {
        assertThatThrownBy(() -> MinorUnits.parse(decimal)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("says why a value is rejected")
    void messages() {
        assertThatThrownBy(() -> MinorUnits.parse("1.234")).hasMessage("more than 2 decimal places: 1.234");
        assertThatThrownBy(() -> MinorUnits.parse(".5")).hasMessage("not a decimal amount: .5");
        assertThatThrownBy(() -> MinorUnits.parse(" ")).hasMessage("amount is blank");
    }

    @Test
    @DisplayName("rejects null and values that overflow a long")
    void overflowAndNull() {
        assertThatThrownBy(() -> MinorUnits.parse(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MinorUnits.parse("92233720368547758.08")).isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> MinorUnits.parse("92233720368547759")).isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> MinorUnits.parse("99999999999999999999")).isInstanceOf(ArithmeticException.class);
        assertThat(MinorUnits.parse("92233720368547758.07")).isEqualTo(Long.MAX_VALUE);
        assertThat(MinorUnits.parse("-92233720368547758.07")).isEqualTo(-Long.MAX_VALUE);
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({"-2000, -20.00", "5, 0.05", "-5, -0.05", "0, 0.00", "1200, 12.00", "4999, 49.99", "10, 0.10"})
    @DisplayName("formats cents with exactly two decimal places")
    void format(long cents, String decimal) {
        assertThat(MinorUnits.format(cents)).isEqualTo(decimal);
    }

    @Test
    @DisplayName("formats the extremes of a long")
    void formatExtremes() {
        assertThat(MinorUnits.format(Long.MIN_VALUE)).isEqualTo("-92233720368547758.08");
        assertThat(MinorUnits.format(Long.MAX_VALUE)).isEqualTo("92233720368547758.07");
    }

    @Property(tries = 2000)
    @Label("format then parse returns the same cents for any amount within 10^12")
    void roundTrip(@ForAll @LongRange(min = -1_000_000_000_000L, max = 1_000_000_000_000L) long cents) {
        assertThat(MinorUnits.parse(MinorUnits.format(cents))).isEqualTo(cents);
    }
}
