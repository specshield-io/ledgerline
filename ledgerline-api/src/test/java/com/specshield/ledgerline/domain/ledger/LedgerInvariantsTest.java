package com.specshield.ledgerline.domain.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class LedgerInvariantsTest {

    static final UUID A = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-00000000000a");
    static final UUID B = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-00000000000b");

    /** A clean ledger with no outside figures. */
    static LedgerFigures clean() {
        return new LedgerFigures(
                List.of(), List.of(), true, 5000, 5000, List.of(), List.of(), Map.of(), Map.of(), null, null, null,
                List.of());
    }

    static InvariantResult result(LedgerFigures f, InvariantCode code) {
        return LedgerInvariants.evaluate(f).stream()
                .filter(r -> r.code() == code)
                .findFirst()
                .orElseThrow();
    }

    static LedgerFigures withTies(Map<String, Long> balances, Map<String, Long> effects, Long p, Long t, Long b) {
        return new LedgerFigures(
                List.of(), List.of(), true, 0, 0, List.of(), List.of(), balances, effects, p, t, b, List.of());
    }

    @Test
    @DisplayName("the codes are I1 to I10 in checklist order, each with a title and how it is checked")
    void codes() {
        assertThat(Arrays.stream(InvariantCode.values()).map(InvariantCode::id))
                .containsExactly("I1", "I2", "I3", "I4", "I5", "I6", "I7", "I8", "I9", "I10");
        assertThat(InvariantCode.values()).allSatisfy(c -> {
            assertThat(c.title()).isNotBlank();
            assertThat(c.howChecked()).isNotBlank();
        });
        assertThat(InvariantStatus.values())
                .containsExactly(InvariantStatus.PASS, InvariantStatus.FAIL, InvariantStatus.NOT_APPLICABLE);
    }

    @Test
    @DisplayName("a clean ledger passes I1 to I6 and I10, with I7 to I9 not applicable without outside figures")
    void cleanLedger() {
        List<InvariantResult> results = LedgerInvariants.evaluate(clean());

        assertThat(results).extracting(InvariantResult::code).containsExactly(InvariantCode.values());
        assertThat(results)
                .extracting(InvariantResult::status)
                .containsExactly(
                        InvariantStatus.PASS,
                        InvariantStatus.PASS,
                        InvariantStatus.PASS,
                        InvariantStatus.PASS,
                        InvariantStatus.PASS,
                        InvariantStatus.PASS,
                        InvariantStatus.NOT_APPLICABLE,
                        InvariantStatus.NOT_APPLICABLE,
                        InvariantStatus.NOT_APPLICABLE,
                        InvariantStatus.PASS);
        InvariantResult i1 = results.getFirst();
        assertThat(i1.expectedMinor()).isZero();
        assertThat(i1.actualMinor()).isZero();
        assertThat(i1.detail()).isEqualTo("no unbalanced entries");
        assertThat(result(clean(), InvariantCode.PROCESSOR_RECEIVABLE_TIES).detail())
                .isEqualTo("no settlement file yet");
        assertThat(result(clean(), InvariantCode.IN_TRANSIT_TIES).detail()).isEqualTo("no settlement file yet");
        assertThat(result(clean(), InvariantCode.CASH_TIES_TO_BANK).detail()).isEqualTo("no bank statement yet");
        assertThat(result(clean(), InvariantCode.CASH_TIES_TO_BANK).expectedMinor())
                .isNull();
        assertThat(result(clean(), InvariantCode.CASH_TIES_TO_BANK).actualMinor())
                .isNull();
        InvariantResult i10 = result(clean(), InvariantCode.SUSPENSE_NOT_AGED);
        assertThat(i10.expectedMinor()).isZero();
        assertThat(i10.actualMinor()).isZero();
    }

    @Test
    @DisplayName("I1, I2, I5 and I6 fail with the number of offenders and their ids")
    void listInvariantsFail() {
        LedgerFigures f = new LedgerFigures(
                List.of(A, B),
                List.of(A),
                true,
                0,
                0,
                List.of(B),
                List.of(A, B),
                Map.of(),
                Map.of(),
                null,
                null,
                null,
                List.of());

        InvariantResult i1 = result(f, InvariantCode.ENTRY_BALANCED);
        assertThat(i1.status()).isEqualTo(InvariantStatus.FAIL);
        assertThat(i1.expectedMinor()).isZero();
        assertThat(i1.actualMinor()).isEqualTo(2);
        assertThat(i1.offendingRefs()).containsExactly(A.toString(), B.toString());
        assertThat(i1.detail()).isEqualTo("2 unbalanced entries");
        assertThat(result(f, InvariantCode.USD_POSITIVE_LINES).actualMinor()).isEqualTo(1);
        assertThat(result(f, InvariantCode.USD_POSITIVE_LINES).status()).isEqualTo(InvariantStatus.FAIL);
        assertThat(result(f, InvariantCode.ONE_CAPTURE_PER_PAID_ORDER).offendingRefs())
                .containsExactly(B.toString());
        assertThat(result(f, InvariantCode.REFUNDS_WITHIN_CAPTURE).actualMinor())
                .isEqualTo(2);
        assertThat(result(f, InvariantCode.REFUNDS_WITHIN_CAPTURE).status()).isEqualTo(InvariantStatus.FAIL);
    }

    @Test
    @DisplayName("I3 fails when a journal trigger is missing")
    void appendOnlyMissing() {
        LedgerFigures f = new LedgerFigures(
                List.of(), List.of(), false, 0, 0, List.of(), List.of(), Map.of(), Map.of(), null, null, null,
                List.of());
        InvariantResult i3 = result(f, InvariantCode.APPEND_ONLY_ENFORCED);
        assertThat(i3.status()).isEqualTo(InvariantStatus.FAIL);
        assertThat(i3.detail()).contains("missing");
        assertThat(result(clean(), InvariantCode.APPEND_ONLY_ENFORCED).detail()).contains("installed");
    }

    @Test
    @DisplayName("I4 compares total debits (expected) with total credits (actual)")
    void trialBalance() {
        InvariantResult ok = result(clean(), InvariantCode.TRIAL_BALANCE_ZERO);
        assertThat(ok.expectedMinor()).isEqualTo(5000);
        assertThat(ok.actualMinor()).isEqualTo(5000);
        assertThat(ok.detail()).isEqualTo("debits 5000, credits 5000, difference 0");

        LedgerFigures off = new LedgerFigures(
                List.of(), List.of(), true, 5000, 4999, List.of(), List.of(), Map.of(), Map.of(), null, null, null,
                List.of());
        InvariantResult bad = result(off, InvariantCode.TRIAL_BALANCE_ZERO);
        assertThat(bad.status()).isEqualTo(InvariantStatus.FAIL);
        assertThat(bad.actualMinor()).isEqualTo(4999);
        assertThat(bad.detail()).endsWith("difference 1");
        LedgerFigures under = new LedgerFigures(
                List.of(), List.of(), true, 4999, 5000, List.of(), List.of(), Map.of(), Map.of(), null, null, null,
                List.of());
        assertThat(result(under, InvariantCode.TRIAL_BALANCE_ZERO).status()).isEqualTo(InvariantStatus.FAIL);
    }

    @Test
    @DisplayName("I7 to I9 pass when balance plus open-break effects equals the outside figure")
    void tiesPass() {
        LedgerFigures f = withTies(
                Map.of("1100", 10_000L, "1010", 3_000L, "1000", 50_000L),
                Map.of("1100", -2_500L, "1000", 100L),
                7_500L,
                3_000L,
                50_100L);

        InvariantResult i7 = result(f, InvariantCode.PROCESSOR_RECEIVABLE_TIES);
        assertThat(i7.status()).isEqualTo(InvariantStatus.PASS);
        assertThat(i7.expectedMinor()).isEqualTo(7_500);
        assertThat(i7.actualMinor()).isEqualTo(7_500);
        assertThat(i7.detail())
                .isEqualTo("1100 plus open-break effects is 7500, MockPay ending balance is 7500, unexplained 0");
        assertThat(result(f, InvariantCode.IN_TRANSIT_TIES).status()).isEqualTo(InvariantStatus.PASS);
        InvariantResult i9 = result(f, InvariantCode.CASH_TIES_TO_BANK);
        assertThat(i9.status()).isEqualTo(InvariantStatus.PASS);
        assertThat(i9.actualMinor()).isEqualTo(50_100);
    }

    @Test
    @DisplayName("I7 to I9 fail with the unexplained difference; a missing account counts as zero")
    void tiesFail() {
        LedgerFigures f = withTies(Map.of("1100", 10_000L), Map.of(), 7_500L, 1L, 0L);

        InvariantResult i7 = result(f, InvariantCode.PROCESSOR_RECEIVABLE_TIES);
        assertThat(i7.status()).isEqualTo(InvariantStatus.FAIL);
        assertThat(i7.expectedMinor()).isEqualTo(7_500);
        assertThat(i7.actualMinor()).isEqualTo(10_000);
        assertThat(i7.detail()).endsWith("unexplained 2500");
        InvariantResult i8 = result(f, InvariantCode.IN_TRANSIT_TIES);
        assertThat(i8.status()).isEqualTo(InvariantStatus.FAIL);
        assertThat(i8.actualMinor()).isZero();
        assertThat(i8.expectedMinor()).isEqualTo(1);
        assertThat(result(f, InvariantCode.CASH_TIES_TO_BANK).status()).isEqualTo(InvariantStatus.PASS);
    }

    @Test
    @DisplayName("I10 fails with the aged suspense items")
    void agedSuspense() {
        LedgerFigures f = new LedgerFigures(
                List.of(),
                List.of(),
                true,
                0,
                0,
                List.of(),
                List.of(),
                Map.of(),
                Map.of(),
                null,
                null,
                null,
                List.of("break-7"));
        InvariantResult i10 = result(f, InvariantCode.SUSPENSE_NOT_AGED);
        assertThat(i10.status()).isEqualTo(InvariantStatus.FAIL);
        assertThat(i10.actualMinor()).isEqualTo(1);
        assertThat(i10.offendingRefs()).containsExactly("break-7");
        assertThat(i10.detail()).isEqualTo("1 aged suspense items");
    }

    @Test
    @DisplayName("offending refs are capped at 20 while the count stays exact")
    void refsCapped() {
        List<UUID> many =
                IntStream.range(0, 25).mapToObj(i -> UUID.randomUUID()).toList();
        LedgerFigures f = new LedgerFigures(
                many, List.of(), true, 0, 0, List.of(), List.of(), Map.of(), Map.of(), null, null, null, List.of());
        InvariantResult i1 = result(f, InvariantCode.ENTRY_BALANCED);
        assertThat(i1.actualMinor()).isEqualTo(25);
        assertThat(i1.offendingRefs()).hasSize(InvariantResult.MAX_REFS);
        assertThat(new InvariantResult(InvariantCode.ENTRY_BALANCED, InvariantStatus.PASS, null, null, "x", null)
                        .offendingRefs())
                .isEmpty();
    }

    @Test
    @DisplayName("figures are copied defensively and null collections become empty")
    void figuresCopies() {
        List<UUID> ids = new ArrayList<>(List.of(A));
        LedgerFigures f = new LedgerFigures(ids, null, true, 0, 0, null, null, null, null, null, null, null, null);
        ids.clear();
        assertThat(f.unbalancedEntryIds()).containsExactly(A);
        assertThat(f.entriesWithBadLines()).isEmpty();
        assertThat(f.paidOrdersWithoutSingleCapture()).isEmpty();
        assertThat(f.ordersRefundedBeyondCapture()).isEmpty();
        assertThat(f.accountBalancesMinor()).isEmpty();
        assertThat(f.openBreakEffectsMinor()).isEmpty();
        assertThat(f.agedSuspenseRefs()).isEmpty();
        assertThatThrownBy(() -> new InvariantResult(null, InvariantStatus.PASS, null, null, "x", List.of()))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("an overflowing balance plus effect throws instead of wrapping around")
    void overflow() {
        LedgerFigures f = withTies(Map.of("1100", Long.MAX_VALUE), Map.of("1100", 1L), 0L, null, null);
        assertThatThrownBy(() -> LedgerInvariants.evaluate(f)).isInstanceOf(ArithmeticException.class);
    }
}
