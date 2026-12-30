package com.specshield.ledgerline.domain.ledger;

import static com.specshield.ledgerline.domain.ledger.AccountCode.CASH_BANK;
import static com.specshield.ledgerline.domain.ledger.AccountCode.OPENING_BALANCE_EQUITY;
import static com.specshield.ledgerline.domain.ledger.AccountCode.PROCESSOR_FEES;
import static com.specshield.ledgerline.domain.ledger.JournalLine.credit;
import static com.specshield.ledgerline.domain.ledger.JournalLine.debit;
import static com.specshield.ledgerline.domain.ledger.LedgerFixtures.ACCT;
import static com.specshield.ledgerline.domain.ledger.LedgerFixtures.ENTRY_ID;
import static com.specshield.ledgerline.domain.ledger.LedgerFixtures.T0;
import static com.specshield.ledgerline.domain.ledger.LedgerFixtures.usd;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.specshield.ledgerline.domain.Money;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class JournalEntryTest {

    private static JournalEntry entry(List<JournalLine> lines) {
        return entry(T0, lines);
    }

    private static JournalEntry entry(Instant at, List<JournalLine> lines) {
        return new JournalEntry(
                ENTRY_ID,
                EntryType.OPENING_BALANCE,
                "OPENING_BALANCE",
                "opening-1",
                ACCT,
                null,
                null,
                null,
                null,
                "Opening balance",
                at,
                lines);
    }

    @Test
    @DisplayName("a journal line rejects a zero amount and null parts")
    void lineValidation() {
        assertThatThrownBy(() -> debit(CASH_BANK, Money.zero()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("1000");
        assertThatThrownBy(() -> new JournalLine(null, Side.DEBIT, usd(1))).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new JournalLine(CASH_BANK, null, usd(1))).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new JournalLine(CASH_BANK, Side.DEBIT, null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("debit, credit and mirrored build the expected lines")
    void lineFactories() {
        assertThat(debit(CASH_BANK, usd(5))).isEqualTo(new JournalLine(CASH_BANK, Side.DEBIT, usd(5)));
        assertThat(credit(CASH_BANK, usd(5))).isEqualTo(new JournalLine(CASH_BANK, Side.CREDIT, usd(5)));
        assertThat(debit(CASH_BANK, usd(5)).mirrored()).isEqualTo(credit(CASH_BANK, usd(5)));
    }

    @Test
    @DisplayName("a balanced entry is accepted and reports its total")
    void balanced() {
        JournalEntry e = entry(List.of(
                debit(CASH_BANK, usd(700)),
                debit(PROCESSOR_FEES, usd(300)),
                credit(OPENING_BALANCE_EQUITY, usd(1000))));
        assertThat(e.total()).isEqualTo(usd(1000));
        assertThat(e.lines()).hasSize(3);
    }

    @Test
    @DisplayName("an entry with fewer than 2 lines is unbalanced")
    void tooFewLines() {
        assertThatThrownBy(() -> entry(List.of()))
                .isInstanceOf(UnbalancedEntryException.class)
                .hasMessageContaining("at least 2 lines, has 0");
        assertThatThrownBy(() -> entry(List.of(debit(CASH_BANK, usd(1)))))
                .isInstanceOf(UnbalancedEntryException.class)
                .hasMessageContaining("has 1");
    }

    @Test
    @DisplayName("debits that differ from credits by one cent are rejected")
    void offByOneCent() {
        assertThatThrownBy(() -> entry(List.of(debit(CASH_BANK, usd(100)), credit(OPENING_BALANCE_EQUITY, usd(99)))))
                .isInstanceOf(UnbalancedEntryException.class)
                .hasMessageContaining("debits 100 != credits 99");
        assertThatThrownBy(() -> entry(List.of(debit(CASH_BANK, usd(99)), credit(OPENING_BALANCE_EQUITY, usd(100)))))
                .isInstanceOf(UnbalancedEntryException.class)
                .hasMessageContaining("debits 99 != credits 100");
    }

    @Test
    @DisplayName("two lines on the same side are unbalanced")
    void sameSide() {
        assertThatThrownBy(() -> entry(List.of(debit(CASH_BANK, usd(1)), debit(OPENING_BALANCE_EQUITY, usd(1)))))
                .isInstanceOf(UnbalancedEntryException.class);
    }

    @Test
    @DisplayName("summing lines that overflow a long throws instead of wrapping around")
    void overflow() {
        List<JournalLine> lines = List.of(
                debit(CASH_BANK, usd(Long.MAX_VALUE)),
                debit(CASH_BANK, usd(1)),
                credit(OPENING_BALANCE_EQUITY, usd(Long.MAX_VALUE)));
        assertThatThrownBy(() -> entry(lines)).isInstanceOf(ArithmeticException.class);
        List<JournalLine> credits = List.of(
                debit(CASH_BANK, usd(Long.MAX_VALUE)),
                credit(OPENING_BALANCE_EQUITY, usd(Long.MAX_VALUE)),
                credit(OPENING_BALANCE_EQUITY, usd(1)));
        assertThatThrownBy(() -> entry(credits)).isInstanceOf(ArithmeticException.class);
    }

    @Test
    @DisplayName("lines are copied defensively and effectiveAt is truncated to microseconds")
    void copiesAndTruncates() {
        List<JournalLine> lines =
                new ArrayList<>(List.of(debit(CASH_BANK, usd(1)), credit(OPENING_BALANCE_EQUITY, usd(1))));
        JournalEntry e = entry(Instant.parse("2026-12-24T10:15:30.123456789Z"), lines);
        lines.clear();
        assertThat(e.lines()).hasSize(2);
        assertThatThrownBy(() -> e.lines().add(debit(CASH_BANK, usd(1))))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThat(e.effectiveAt()).isEqualTo(Instant.parse("2026-12-24T10:15:30.123456Z"));
    }

    @Test
    @DisplayName("every required field is checked for null; the optional ids may be null")
    void requiredFields() {
        List<JournalLine> ok = List.of(debit(CASH_BANK, usd(1)), credit(OPENING_BALANCE_EQUITY, usd(1)));
        EntryType t = EntryType.OPENING_BALANCE;
        assertThatThrownBy(() -> new JournalEntry(null, t, "S", "1", ACCT, null, null, null, null, "d", T0, ok))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("id");
        assertThatThrownBy(() -> new JournalEntry(ENTRY_ID, null, "S", "1", ACCT, null, null, null, null, "d", T0, ok))
                .hasMessage("type");
        assertThatThrownBy(() -> new JournalEntry(ENTRY_ID, t, null, "1", ACCT, null, null, null, null, "d", T0, ok))
                .hasMessage("sourceType");
        assertThatThrownBy(() -> new JournalEntry(ENTRY_ID, t, "S", null, ACCT, null, null, null, null, "d", T0, ok))
                .hasMessage("sourceId");
        assertThatThrownBy(() -> new JournalEntry(ENTRY_ID, t, "S", "1", null, null, null, null, null, "d", T0, ok))
                .hasMessage("processorAccountId");
        assertThatThrownBy(() -> new JournalEntry(ENTRY_ID, t, "S", "1", ACCT, null, null, null, null, null, T0, ok))
                .hasMessage("description");
        assertThatThrownBy(() -> new JournalEntry(ENTRY_ID, t, "S", "1", ACCT, null, null, null, null, "d", null, ok))
                .hasMessage("effectiveAt");
        assertThatThrownBy(() -> new JournalEntry(ENTRY_ID, t, "S", "1", ACCT, null, null, null, null, "d", T0, null))
                .hasMessage("lines");
    }
}
