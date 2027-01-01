package com.specshield.ledgerline.domain.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ChartOfAccountsTest {

    @Test
    @DisplayName("the chart of accounts has the 11 ADR 0007 codes with their types and normal sides")
    void chartOfAccounts() {
        assertThat(Arrays.stream(AccountCode.values()).map(a -> a.code() + " " + a.type() + " " + a.normalSide()))
                .containsExactly(
                        "1000 ASSET DEBIT",
                        "1010 ASSET DEBIT",
                        "1100 ASSET DEBIT",
                        "1900 ASSET DEBIT",
                        "3000 EQUITY CREDIT",
                        "4000 REVENUE CREDIT",
                        "4900 REVENUE DEBIT",
                        "6000 EXPENSE DEBIT",
                        "6010 EXPENSE DEBIT",
                        "6020 EXPENSE DEBIT",
                        "6900 EXPENSE DEBIT");
    }

    @ParameterizedTest
    @EnumSource(AccountCode.class)
    @DisplayName("fromCode finds every account by its code")
    void fromCodeRoundTrips(AccountCode account) {
        assertThat(AccountCode.fromCode(account.code())).isSameAs(account);
    }

    @Test
    @DisplayName("fromCode rejects an unknown account code")
    void fromCodeRejectsUnknown() {
        assertThatThrownBy(() -> AccountCode.fromCode("9999"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("9999");
    }

    @Test
    @DisplayName("sides use the stored codes D and C and know their opposite")
    void sides() {
        assertThat(Side.DEBIT.code()).isEqualTo("D");
        assertThat(Side.CREDIT.code()).isEqualTo("C");
        assertThat(Side.fromCode("D")).isSameAs(Side.DEBIT);
        assertThat(Side.fromCode("C")).isSameAs(Side.CREDIT);
        assertThat(Side.DEBIT.opposite()).isSameAs(Side.CREDIT);
        assertThat(Side.CREDIT.opposite()).isSameAs(Side.DEBIT);
        assertThatThrownBy(() -> Side.fromCode("X")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("there are exactly the 12 entry types of ADR 0007 and 5 account types")
    void enums() {
        assertThat(EntryType.values())
                .extracting(Enum::name)
                .containsExactly(
                        "OPENING_BALANCE",
                        "CAPTURE",
                        "REFUND",
                        "DISPUTE",
                        "FEE_ADJUSTMENT",
                        "PAYOUT",
                        "PAYOUT_REVERSAL",
                        "BANK_DEPOSIT",
                        "BANK_FEE",
                        "UNIDENTIFIED_RECEIPT",
                        "WRITE_OFF",
                        "REVERSAL");
        assertThat(AccountType.values())
                .extracting(Enum::name)
                .containsExactly("ASSET", "LIABILITY", "EQUITY", "REVENUE", "EXPENSE");
    }
}
