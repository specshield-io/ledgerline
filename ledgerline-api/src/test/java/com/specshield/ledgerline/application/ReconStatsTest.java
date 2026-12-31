package com.specshield.ledgerline.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.specshield.ledgerline.application.BreakStore.StoredBreak;
import com.specshield.ledgerline.domain.ledger.InvariantCode;
import com.specshield.ledgerline.domain.ledger.InvariantResult;
import com.specshield.ledgerline.domain.ledger.InvariantStatus;
import com.specshield.ledgerline.domain.recon.BreakLayer;
import com.specshield.ledgerline.domain.recon.BreakStatus;
import com.specshield.ledgerline.domain.recon.BreakType;
import com.specshield.ledgerline.domain.recon.MatchResult;
import com.specshield.ledgerline.domain.recon.MatchRule;
import com.specshield.ledgerline.domain.recon.PayoutStatus;
import com.specshield.ledgerline.domain.recon.ReportingCategory;
import com.specshield.ledgerline.domain.recon.SettlementLine;
import com.specshield.ledgerline.domain.recon.SettlementPayout;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ReconStatsTest {

    static final Instant AT = Instant.parse("2026-12-24T00:00:00Z");

    static SettlementLine line(long id, String txn, ReportingCategory category, long net) {
        return new SettlementLine(
                id,
                (int) id,
                txn,
                "po_x",
                AT,
                category,
                null,
                null,
                net,
                0,
                net,
                AT,
                LocalDate.parse("2026-12-24"),
                "d",
                null,
                null);
    }

    static SettlementPayout payout(String id, long amount, PayoutStatus status) {
        return new SettlementPayout(id, AT, LocalDate.parse("2026-12-24"), amount, status, null, "PO-X", "MOCKPAY");
    }

    static MatchResult match(MatchRule rule, long amount) {
        return new MatchResult(BreakLayer.L1, rule, null, null, null, null, amount, 100, Map.of());
    }

    static StoredBreak stored(BreakType type, BreakStatus status, Long expected, Long actual) {
        return new StoredBreak(
                1,
                null,
                type.layer(),
                type,
                type.defaultSeverity(),
                status,
                type.owner(),
                null,
                null,
                null,
                null,
                null,
                null,
                expected,
                actual,
                Map.of(),
                AT,
                null,
                AT,
                null,
                List.of(),
                List.of(),
                null,
                null,
                0);
    }

    static InvariantResult result(InvariantCode code, InvariantStatus status, Long expected, Long actual) {
        return new InvariantResult(code, status, expected, actual, "d", List.of());
    }

    @Test
    @DisplayName("stats count eligible items, auto-matches, open breaks and invariants, in fixed keys")
    void compute() {
        Map<String, Long> stats = ReconStats.compute(new ReconStats.Inputs(
                7,
                List.of(
                        line(1, "txn_1", ReportingCategory.CHARGE, 4824),
                        line(2, "txn_1", ReportingCategory.CHARGE, 4824),
                        line(3, "txn_2", ReportingCategory.REFUND, -2000),
                        line(4, "txn_3", ReportingCategory.DISPUTE, -6499),
                        line(5, "txn_4", ReportingCategory.PAYOUT_REVERSAL, 500),
                        line(6, "txn_5", ReportingCategory.FEE, -100),
                        line(7, "txn_6", ReportingCategory.PAYOUT, -2324)),
                List.of(payout("po_a", 2324, PayoutStatus.PAID), payout("po_b", 999, PayoutStatus.FAILED)),
                3,
                List.of(
                        match(MatchRule.R1, 4824),
                        match(MatchRule.R1, -2000),
                        match(MatchRule.R2, 2324),
                        match(MatchRule.R3, 2324),
                        match(MatchRule.R4, 1),
                        match(MatchRule.MANUAL, 7)),
                List.of(
                        stored(BreakType.FEE_MISMATCH, BreakStatus.OPEN, 175L, 186L),
                        stored(BreakType.PAYOUT_IN_TRANSIT, BreakStatus.IN_TRANSIT, 16843L, null),
                        stored(BreakType.UNEXPECTED_BANK_DEBIT, BreakStatus.PENDING_APPROVAL, null, 3500L),
                        stored(BreakType.UNEXPECTED_BANK_CREDIT, BreakStatus.AUTO_CLEARED, null, 25000L)),
                List.of(
                        result(InvariantCode.ENTRY_BALANCED, InvariantStatus.PASS, 0L, 0L),
                        result(InvariantCode.PROCESSOR_RECEIVABLE_TIES, InvariantStatus.FAIL, 100L, 89L),
                        result(InvariantCode.IN_TRANSIT_TIES, InvariantStatus.NOT_APPLICABLE, null, null),
                        result(InvariantCode.CASH_TIES_TO_BANK, InvariantStatus.FAIL, 1000L, 1035L)),
                Instant.ofEpochMilli(1_000),
                null));

        assertThat(stats)
                .containsExactly(
                        Map.entry("ledgerItems", 7L),
                        Map.entry("settlementLines", 7L),
                        Map.entry("bankLines", 3L),
                        Map.entry("eligibleCount", 5L),
                        Map.entry("eligibleMinor", 4824L + 2000 + 6499 + 500 + 2324),
                        Map.entry("autoMatchedCount", 4L),
                        Map.entry("autoMatchedMinor", 4824L + 2000 + 2324 + 1),
                        Map.entry("autoMatchRateCountBps", 8000L),
                        Map.entry(
                                "autoMatchRateValueBps",
                                10_000L * (4824 + 2000 + 2324 + 1) / (4824 + 2000 + 6499 + 500 + 2324)),
                        Map.entry("openBreaks", 3L),
                        Map.entry("openBreaksMinor", 11L + 16843 + 3500),
                        Map.entry("inTransitMinor", 16843L),
                        Map.entry("unexplainedProcessorMinor", -11L),
                        Map.entry("unexplainedInTransitMinor", 0L),
                        Map.entry("unexplainedCashMinor", 35L),
                        Map.entry("invariantsPassed", 1L),
                        Map.entry("invariantsFailed", 2L),
                        Map.entry("invariantsNotApplicable", 1L),
                        Map.entry("settlementReceivedAtEpochMs", 1_000L),
                        Map.entry("bankReceivedAtEpochMs", 0L));
    }

    @Test
    @DisplayName("rates are floored basis points and 0 when nothing is eligible")
    void bps() {
        assertThat(ReconStats.bps(1, 3)).isEqualTo(3333);
        assertThat(ReconStats.bps(2, 3)).isEqualTo(6666);
        assertThat(ReconStats.bps(3, 3)).isEqualTo(10_000);
        assertThat(ReconStats.bps(5, 0)).isZero();

        Map<String, Long> empty = ReconStats.compute(new ReconStats.Inputs(
                0, List.of(), List.of(), 0, List.of(), List.of(), List.of(), null, Instant.ofEpochMilli(5)));
        assertThat(empty.get("autoMatchRateCountBps")).isZero();
        assertThat(empty.get("autoMatchRateValueBps")).isZero();
        assertThat(empty.get("unexplainedCashMinor")).isZero();
        assertThat(empty.get("bankReceivedAtEpochMs")).isEqualTo(5);
        assertThat(empty.get("settlementReceivedAtEpochMs")).isZero();
    }
}
