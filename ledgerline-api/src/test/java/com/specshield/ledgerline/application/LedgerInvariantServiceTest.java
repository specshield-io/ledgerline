package com.specshield.ledgerline.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.specshield.ledgerline.ReconSamples;
import com.specshield.ledgerline.domain.Money;
import com.specshield.ledgerline.domain.ledger.EntrySource;
import com.specshield.ledgerline.domain.ledger.InvariantCode;
import com.specshield.ledgerline.domain.ledger.InvariantResult;
import com.specshield.ledgerline.domain.ledger.InvariantStatus;
import com.specshield.ledgerline.domain.ledger.PostingRules;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class LedgerInvariantServiceTest {

    static final String ACCT = "mp_acct_live";

    final LedgerQueries queries = mock(LedgerQueries.class);
    final InMemory.Journal journal = new InMemory.Journal();
    final SettlementStore settlements = mock(SettlementStore.class);
    final BankStatementStore statements = mock(BankStatementStore.class);
    final BreakStore breaks = mock(BreakStore.class);
    final LedgerInvariantService service = new LedgerInvariantService(
            queries, journal, settlements, statements, ReconSamples.calendar(), ReconSamples.properties(), breaks);

    private void cleanLedger(Map<String, Long> balances) {
        when(queries.unbalancedEntryIds()).thenReturn(List.of());
        when(queries.entriesWithBadLines()).thenReturn(List.of());
        when(queries.appendOnlyTriggersPresent()).thenReturn(true);
        when(queries.totalDebitsCredits()).thenReturn(new long[] {500, 500});
        when(queries.paidOrdersWithoutSingleCapture()).thenReturn(List.of());
        when(queries.ordersRefundedBeyondCapture()).thenReturn(List.of());
        when(queries.accountBalances(ACCT)).thenReturn(balances);
    }

    private static InvariantResult result(List<InvariantResult> results, InvariantCode code) {
        return results.stream().filter(r -> r.code() == code).findFirst().orElseThrow();
    }

    private UUID suspense(String effective) {
        return suspense(effective, ACCT);
    }

    private UUID suspense(String effective, String account) {
        UUID id = UUID.randomUUID();
        journal.insertIfAbsent(
                PostingRules.unidentifiedReceipt(
                        new EntrySource(id, "BANK_LINE", id.toString(), account, Instant.parse(effective)),
                        Money.usd(100)),
                "test",
                Instant.parse(effective));
        return id;
    }

    @Test
    @DisplayName("the service feeds every ledger query into the invariants; without outside files I7 to I9 are N/A")
    void evaluate() {
        UUID entry = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-000000000001");
        UUID order = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-000000000002");
        when(queries.unbalancedEntryIds()).thenReturn(List.of(entry));
        when(queries.entriesWithBadLines()).thenReturn(List.of());
        when(queries.appendOnlyTriggersPresent()).thenReturn(true);
        when(queries.totalDebitsCredits()).thenReturn(new long[] {700, 600});
        when(queries.paidOrdersWithoutSingleCapture()).thenReturn(List.of(order));
        when(queries.ordersRefundedBeyondCapture()).thenReturn(List.of());
        when(queries.accountBalances(ACCT)).thenReturn(Map.of("1100", 100L));

        List<InvariantResult> results = service.evaluate(ACCT);

        assertThat(results)
                .extracting(InvariantResult::status)
                .containsExactly(
                        InvariantStatus.FAIL,
                        InvariantStatus.PASS,
                        InvariantStatus.PASS,
                        InvariantStatus.FAIL,
                        InvariantStatus.FAIL,
                        InvariantStatus.PASS,
                        InvariantStatus.NOT_APPLICABLE,
                        InvariantStatus.NOT_APPLICABLE,
                        InvariantStatus.NOT_APPLICABLE,
                        InvariantStatus.PASS);
        assertThat(results.get(0).offendingRefs()).containsExactly(entry.toString());
        assertThat(results.get(3).expectedMinor()).isEqualTo(700);
        assertThat(results.get(3).actualMinor()).isEqualTo(600);
        assertThat(results.get(4).code()).isEqualTo(InvariantCode.ONE_CAPTURE_PER_PAID_ORDER);
        assertThat(results.get(4).offendingRefs()).containsExactly(order.toString());
        verify(settlements, never()).unmatchedPaidPayoutsMinor(anyString());
    }

    @Test
    @DisplayName("with a settlement file and a bank statement, I7 to I9 compare the ledger with them")
    void outsideFigures() {
        cleanLedger(Map.of("1100", 0L, "1010", 16843L, "1000", 1_538_343L));
        when(settlements.latestEndingBalance(ACCT)).thenReturn(Optional.of(0L));
        when(settlements.unmatchedPaidPayoutsMinor(ACCT)).thenReturn(16843L);
        when(statements.latestClosingLedger(ACCT)).thenReturn(Optional.of(1_538_344L));

        List<InvariantResult> results = service.evaluate(ACCT);

        InvariantResult i7 = result(results, InvariantCode.PROCESSOR_RECEIVABLE_TIES);
        assertThat(i7.status()).isEqualTo(InvariantStatus.PASS);
        assertThat(i7.expectedMinor()).isZero();
        InvariantResult i8 = result(results, InvariantCode.IN_TRANSIT_TIES);
        assertThat(i8.status()).isEqualTo(InvariantStatus.PASS);
        assertThat(i8.expectedMinor()).isEqualTo(16843);
        InvariantResult i9 = result(results, InvariantCode.CASH_TIES_TO_BANK);
        assertThat(i9.status()).isEqualTo(InvariantStatus.FAIL);
        assertThat(i9.expectedMinor()).isEqualTo(1_538_344);
        assertThat(i9.actualMinor()).isEqualTo(1_538_343);
    }

    @Test
    @DisplayName("open-break effects explain a difference: 1100 off by 11 with a -11 effect ties to MockPay")
    void openBreakEffects() {
        cleanLedger(Map.of("1100", 11L));
        when(settlements.latestEndingBalance(ACCT)).thenReturn(Optional.of(0L));
        when(breaks.openEffectsByAccount(ACCT)).thenReturn(Map.of("1100", -11L));

        InvariantResult i7 = result(service.evaluate(ACCT), InvariantCode.PROCESSOR_RECEIVABLE_TIES);

        assertThat(i7.status()).isEqualTo(InvariantStatus.PASS);
        assertThat(i7.actualMinor()).isZero();
    }

    @Test
    @DisplayName("unidentified receipts more than 2 business days older than the latest bank statement are aged")
    void agedSuspense() {
        cleanLedger(Map.of("1900", -400L));
        when(statements.latestAsOfDate(ACCT)).thenReturn(Optional.of(LocalDate.parse("2026-12-24")));
        UUID friday = suspense("2026-12-18T15:00:00Z"); // 4 business days before Thursday 2026-12-24
        UUID monday = suspense("2026-12-21T23:59:00Z"); // 3
        suspense("2026-12-22T00:00:00Z"); // 2: not yet aged
        suspense("2026-12-24T09:00:00Z"); // 0
        suspense("2026-12-01T09:00:00Z", "mp_acct_other");
        UUID capture = UUID.randomUUID();
        journal.insertIfAbsent(
                PostingRules.payout(
                        new EntrySource(
                                capture, "SETTLEMENT_PAYOUT", "po_x", ACCT, Instant.parse("2026-12-01T00:00:00Z")),
                        "po_x",
                        Money.usd(100)),
                "test",
                Instant.parse("2026-12-01T00:00:00Z"));

        InvariantResult i10 = result(service.evaluate(ACCT), InvariantCode.SUSPENSE_NOT_AGED);

        assertThat(i10.status()).isEqualTo(InvariantStatus.FAIL);
        assertThat(i10.offendingRefs()).containsExactly(friday.toString(), monday.toString());
    }

    @Test
    @DisplayName("nothing is aged while suspense is zero, or before any bank statement")
    void suspenseNotAged() {
        suspense("2026-12-01T09:00:00Z");
        cleanLedger(Map.of("1900", 0L));
        when(statements.latestAsOfDate(ACCT)).thenReturn(Optional.of(LocalDate.parse("2026-12-24")));

        assertThat(result(service.evaluate(ACCT), InvariantCode.SUSPENSE_NOT_AGED)
                        .status())
                .isEqualTo(InvariantStatus.PASS);
        verify(statements, never()).latestAsOfDate(ACCT);

        cleanLedger(Map.of("1900", -100L));
        when(statements.latestAsOfDate(ACCT)).thenReturn(Optional.empty());
        assertThat(result(service.evaluate(ACCT), InvariantCode.SUSPENSE_NOT_AGED)
                        .status())
                .isEqualTo(InvariantStatus.PASS);
    }
}
