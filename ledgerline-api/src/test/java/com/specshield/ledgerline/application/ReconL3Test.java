package com.specshield.ledgerline.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.specshield.ledgerline.ReconSamples;
import com.specshield.ledgerline.domain.ledger.InvariantCode;
import com.specshield.ledgerline.domain.ledger.InvariantResult;
import com.specshield.ledgerline.domain.ledger.InvariantStatus;
import com.specshield.ledgerline.domain.recon.BreakDraft;
import com.specshield.ledgerline.domain.recon.BreakLayer;
import com.specshield.ledgerline.domain.recon.BreakStatus;
import com.specshield.ledgerline.domain.recon.BreakType;
import com.specshield.ledgerline.domain.recon.Severity;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ReconL3Test {

    static InvariantResult result(InvariantCode code, InvariantStatus status, Long expected, Long actual) {
        return new InvariantResult(code, status, expected, actual, "detail", List.of());
    }

    @Test
    @DisplayName("failed I7 and I8 are CLEARING_NOT_EXPLAINED, I9 CASH_VARIANCE and I10 SUSPENSE_AGED")
    void breaksFor() {
        List<BreakDraft> drafts = ReconL3.breaksFor(
                List.of(
                        result(InvariantCode.ENTRY_BALANCED, InvariantStatus.FAIL, 0L, 1L),
                        result(InvariantCode.PROCESSOR_RECEIVABLE_TIES, InvariantStatus.FAIL, 0L, -11L),
                        result(InvariantCode.IN_TRANSIT_TIES, InvariantStatus.FAIL, 16843L, 0L),
                        result(InvariantCode.CASH_TIES_TO_BANK, InvariantStatus.PASS, 100L, 100L),
                        result(InvariantCode.SUSPENSE_NOT_AGED, InvariantStatus.FAIL, 0L, 2L)),
                1_000_000);

        assertThat(drafts)
                .extracting(BreakDraft::type)
                .containsExactly(
                        BreakType.CLEARING_NOT_EXPLAINED, BreakType.CLEARING_NOT_EXPLAINED, BreakType.SUSPENSE_AGED);
        BreakDraft first = drafts.getFirst();
        assertThat(first.layer()).isEqualTo(BreakLayer.L3);
        assertThat(first.initialStatus()).isEqualTo(BreakStatus.OPEN);
        assertThat(first.severity()).isEqualTo(Severity.SEV1);
        assertThat(first.expectedMinor()).isZero();
        assertThat(first.actualMinor()).isEqualTo(-11);
        assertThat(first.ledgerEffects()).isEmpty();
        assertThat(first.suggestedAction()).isEqualTo("EXPLAIN_PROCESSOR_RECEIVABLE");
        assertThat(drafts.get(1).suggestedAction()).isEqualTo("EXPLAIN_CASH_IN_TRANSIT");
        assertThat(drafts.get(2).suggestedAction()).isEqualTo("CLEAR_AGED_SUSPENSE");
        assertThat(drafts.get(2).severity()).isEqualTo(Severity.SEV2);

        BreakDraft cash = ReconL3.breaksFor(
                        List.of(result(InvariantCode.CASH_TIES_TO_BANK, InvariantStatus.FAIL, 100L, 90L)), 1_000_000)
                .getFirst();
        assertThat(cash.type()).isEqualTo(BreakType.CASH_VARIANCE);
        assertThat(cash.suggestedAction()).isEqualTo("EXPLAIN_CASH_VARIANCE");
        assertThat(ReconL3.breaksFor(
                        List.of(result(InvariantCode.SUSPENSE_NOT_AGED, InvariantStatus.NOT_APPLICABLE, null, null)),
                        1_000_000))
                .isEmpty();
        assertThat(ReconL3.breaksFor(
                                List.of(result(InvariantCode.SUSPENSE_NOT_AGED, InvariantStatus.FAIL, 0L, 2_000_000L)),
                                1_000_000)
                        .getFirst()
                        .severity())
                .isEqualTo(Severity.SEV1);
    }

    @Test
    @DisplayName("an L3 break's suggested action names its invariant")
    void invariantOf() {
        for (InvariantCode code : ReconL3.ACTIONS.keySet()) {
            assertThat(ReconL3.invariantOf(ReconL3.ACTIONS.get(code))).contains(code);
        }
        assertThat(ReconL3.invariantOf("PICK_CANDIDATE")).isEmpty();
        assertThat(ReconL3.invariantOf(null)).isEmpty();
        assertThat(ReconL3.typeFor(InvariantCode.TRIAL_BALANCE_ZERO)).isNull();
    }

    @Test
    @DisplayName("SLAs end at 23:59:59Z of the due business day; an in-transit payout is due by its expected-by date")
    void slaDueAt() {
        LocalDate thursday = LocalDate.parse("2026-12-24");
        var calendar = ReconSamples.calendar();

        assertThat(ReconL3.slaDueAt(BreakType.MISSING_IN_LEDGER, null, thursday, calendar))
                .isEqualTo(Instant.parse("2026-12-28T23:59:59Z"));
        assertThat(ReconL3.slaDueAt(BreakType.FEE_MISMATCH, null, thursday, calendar))
                .isEqualTo(Instant.parse("2027-01-04T23:59:59Z"));
        assertThat(ReconL3.slaDueAt(BreakType.PAYOUT_IN_TRANSIT, LocalDate.parse("2026-12-30"), thursday, calendar))
                .isEqualTo(Instant.parse("2026-12-30T23:59:59Z"));
        assertThat(ReconL3.slaDueAt(BreakType.PAYOUT_IN_TRANSIT, null, thursday, calendar))
                .isEqualTo(Instant.parse("2026-12-24T23:59:59Z"));
        assertThat(ReconL3.slaDueAt(BreakType.AMBIGUOUS_MATCH, LocalDate.parse("2027-02-01"), thursday, calendar))
                .isEqualTo(Instant.parse("2026-12-29T23:59:59Z"));
    }
}
