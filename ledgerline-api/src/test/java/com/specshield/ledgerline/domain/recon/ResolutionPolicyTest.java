package com.specshield.ledgerline.domain.recon;

import static com.specshield.ledgerline.domain.recon.ResolutionCode.BANK_ERROR_CLAIMED;
import static com.specshield.ledgerline.domain.recon.ResolutionCode.BOOKED_ADJUSTMENT;
import static com.specshield.ledgerline.domain.recon.ResolutionCode.DUPLICATE_IGNORED;
import static com.specshield.ledgerline.domain.recon.ResolutionCode.MATCHED_LATE;
import static com.specshield.ledgerline.domain.recon.ResolutionCode.MATCHED_MANUALLY;
import static com.specshield.ledgerline.domain.recon.ResolutionCode.PSP_ERROR_CLAIMED;
import static com.specshield.ledgerline.domain.recon.ResolutionCode.WRITE_OFF;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ResolutionPolicyTest {

    @Test
    @DisplayName("each break type allows exactly the codes of the policy table, in its order")
    void allowed() {
        Map<BreakType, List<ResolutionCode>> expected = Map.ofEntries(
                Map.entry(BreakType.MISSING_IN_LEDGER, List.of(BOOKED_ADJUSTMENT, PSP_ERROR_CLAIMED)),
                Map.entry(BreakType.MISSING_AT_PROCESSOR, List.of(PSP_ERROR_CLAIMED, WRITE_OFF)),
                Map.entry(BreakType.AMOUNT_MISMATCH, List.of(PSP_ERROR_CLAIMED, WRITE_OFF)),
                Map.entry(BreakType.FEE_MISMATCH, List.of(BOOKED_ADJUSTMENT, PSP_ERROR_CLAIMED)),
                Map.entry(BreakType.REFUND_NOT_BOOKED, List.of(BOOKED_ADJUSTMENT)),
                Map.entry(BreakType.DISPUTE_NOT_BOOKED, List.of(BOOKED_ADJUSTMENT)),
                Map.entry(BreakType.PAYOUT_REVERSAL_NOT_BOOKED, List.of(BOOKED_ADJUSTMENT)),
                Map.entry(BreakType.DUPLICATE_SETTLEMENT_LINE, List.of(DUPLICATE_IGNORED, PSP_ERROR_CLAIMED)),
                Map.entry(BreakType.PAYOUT_NETTING_DIFFERENCE, List.of(DUPLICATE_IGNORED, PSP_ERROR_CLAIMED)),
                Map.entry(BreakType.PAYOUT_OVERDUE, List.of(PSP_ERROR_CLAIMED, BANK_ERROR_CLAIMED)),
                Map.entry(BreakType.PAYOUT_AMOUNT_MISMATCH, List.of(BANK_ERROR_CLAIMED, PSP_ERROR_CLAIMED)),
                Map.entry(BreakType.AMBIGUOUS_MATCH, List.of(MATCHED_MANUALLY)),
                Map.entry(BreakType.UNEXPECTED_BANK_CREDIT, List.of(BANK_ERROR_CLAIMED)),
                Map.entry(BreakType.UNEXPECTED_BANK_DEBIT, List.of(BOOKED_ADJUSTMENT, BANK_ERROR_CLAIMED)),
                Map.entry(BreakType.PAYOUT_IN_TRANSIT, List.of()),
                Map.entry(BreakType.CLEARING_NOT_EXPLAINED, List.of()),
                Map.entry(BreakType.CASH_VARIANCE, List.of()),
                Map.entry(BreakType.SUSPENSE_AGED, List.of()));
        assertThat(expected).hasSize(BreakType.values().length);
        for (BreakType type : BreakType.values()) {
            assertThat(ResolutionPolicy.allowed(type)).as(type.name()).isEqualTo(expected.get(type));
        }
    }

    @Test
    @DisplayName("adjustments and write-offs always need approval; other codes from the threshold on")
    void approval() {
        assertThat(ResolutionPolicy.requiresApproval(BOOKED_ADJUSTMENT, 1, 100_000))
                .isTrue();
        assertThat(ResolutionPolicy.requiresApproval(WRITE_OFF, 0, 100_000)).isTrue();
        assertThat(ResolutionPolicy.requiresApproval(PSP_ERROR_CLAIMED, 99_999, 100_000))
                .isFalse();
        assertThat(ResolutionPolicy.requiresApproval(PSP_ERROR_CLAIMED, 100_000, 100_000))
                .isTrue();
        assertThat(ResolutionPolicy.requiresApproval(MATCHED_MANUALLY, -100_000, 100_000))
                .isTrue();
        assertThat(ResolutionPolicy.requiresApproval(DUPLICATE_IGNORED, -99_999, 100_000))
                .isFalse();
        assertThat(ResolutionPolicy.requiresCandidate(MATCHED_MANUALLY)).isTrue();
        assertThat(ResolutionPolicy.requiresCandidate(MATCHED_LATE)).isFalse();
    }
}
