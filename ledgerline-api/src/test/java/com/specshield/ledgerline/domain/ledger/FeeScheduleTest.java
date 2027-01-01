package com.specshield.ledgerline.domain.ledger;

import static com.specshield.ledgerline.domain.ledger.LedgerFixtures.usd;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class FeeScheduleTest {

    @ParameterizedTest(name = "gross {0} -> fee {1}")
    @CsvSource({"4999, 175", "2500, 103", "12000, 378", "8999, 291", "32, 31"})
    @DisplayName("the default schedule is 290 bps rounded half up plus 30 cents")
    void defaultSchedule(long gross, long fee) {
        assertThat(FeeSchedule.DEFAULT.feeFor(usd(gross))).isEqualTo(usd(fee));
    }

    @Test
    @DisplayName("rounding is half up: exactly half a cent rounds up, just below rounds down")
    void halfUp() {
        FeeSchedule half = new FeeSchedule(5000, 0); // 50 %
        assertThat(half.feeFor(usd(3))).isEqualTo(usd(2)); // 1.5 -> 2
        assertThat(half.feeFor(usd(5))).isEqualTo(usd(3)); // 2.5 -> 3
        FeeSchedule bps1 = new FeeSchedule(1, 0);
        assertThat(bps1.feeFor(usd(4_999))).isEqualTo(usd(0)); // 0.4999 -> 0
        assertThat(bps1.feeFor(usd(5_000))).isEqualTo(usd(1)); // 0.5 -> 1
    }

    @Test
    @DisplayName("the fixed fee is added after rounding")
    void fixedFee() {
        assertThat(new FeeSchedule(0, 30).feeFor(usd(10_000))).isEqualTo(usd(30));
        assertThat(new FeeSchedule(5_000, 7).feeFor(usd(100))).isEqualTo(usd(57));
    }

    @ParameterizedTest(name = "gross {0} -> fee {1}")
    @CsvSource({"0, 0", "1, 0", "30, 0", "31, 0", "32, 31"})
    @DisplayName("the fee is waived when it would not be smaller than the gross amount")
    void microPaymentWaiver(long gross, long fee) {
        assertThat(FeeSchedule.DEFAULT.feeFor(usd(gross))).isEqualTo(usd(fee));
        assertThat(new FeeSchedule(10_000, 0).feeFor(usd(100))).isEqualTo(usd(0));
        assertThat(new FeeSchedule(9_999, 0).feeFor(usd(10_000))).isEqualTo(usd(9_999));
    }

    @Test
    @DisplayName("bps outside 0..10000 and a negative fixed fee are rejected")
    void validation() {
        assertThatThrownBy(() -> new FeeSchedule(-1, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FeeSchedule(10_001, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FeeSchedule(0, -1)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new FeeSchedule(0, 0).feeFor(usd(100))).isEqualTo(usd(0));
        assertThat(new FeeSchedule(10_000, 0).feeFor(usd(100))).isEqualTo(usd(0));
    }

    @Test
    @DisplayName("overflow throws instead of wrapping around")
    void overflow() {
        assertThatThrownBy(() -> FeeSchedule.DEFAULT.feeFor(usd(Long.MAX_VALUE / 100)))
                .isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> new FeeSchedule(10_000, Long.MAX_VALUE).feeFor(usd(1)))
                .isInstanceOf(ArithmeticException.class);
    }
}
