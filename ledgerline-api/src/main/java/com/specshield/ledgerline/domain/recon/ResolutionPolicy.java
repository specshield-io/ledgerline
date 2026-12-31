package com.specshield.ledgerline.domain.recon;

import static com.specshield.ledgerline.domain.recon.ResolutionCode.BANK_ERROR_CLAIMED;
import static com.specshield.ledgerline.domain.recon.ResolutionCode.BOOKED_ADJUSTMENT;
import static com.specshield.ledgerline.domain.recon.ResolutionCode.DUPLICATE_IGNORED;
import static com.specshield.ledgerline.domain.recon.ResolutionCode.MATCHED_MANUALLY;
import static com.specshield.ledgerline.domain.recon.ResolutionCode.PSP_ERROR_CLAIMED;
import static com.specshield.ledgerline.domain.recon.ResolutionCode.WRITE_OFF;

import java.util.List;

/**
 * Which resolution codes an operator may propose for each break type (ADR 0007, D10). A SpecShield demo policy. The
 * system owns PAYOUT_IN_TRANSIT and the L3 types: they clear themselves when the money arrives or the balance ties.
 */
public final class ResolutionPolicy {

    private ResolutionPolicy() {}

    public static List<ResolutionCode> allowed(BreakType type) {
        return switch (type) {
            case MISSING_IN_LEDGER, FEE_MISMATCH -> List.of(BOOKED_ADJUSTMENT, PSP_ERROR_CLAIMED);
            case MISSING_AT_PROCESSOR, AMOUNT_MISMATCH -> List.of(PSP_ERROR_CLAIMED, WRITE_OFF);
            case REFUND_NOT_BOOKED, DISPUTE_NOT_BOOKED, PAYOUT_REVERSAL_NOT_BOOKED -> List.of(BOOKED_ADJUSTMENT);
            case DUPLICATE_SETTLEMENT_LINE, PAYOUT_NETTING_DIFFERENCE -> List.of(DUPLICATE_IGNORED, PSP_ERROR_CLAIMED);
            case PAYOUT_OVERDUE -> List.of(PSP_ERROR_CLAIMED, BANK_ERROR_CLAIMED);
            case PAYOUT_AMOUNT_MISMATCH -> List.of(BANK_ERROR_CLAIMED, PSP_ERROR_CLAIMED);
            case AMBIGUOUS_MATCH -> List.of(MATCHED_MANUALLY);
            case UNEXPECTED_BANK_CREDIT -> List.of(BANK_ERROR_CLAIMED);
            case UNEXPECTED_BANK_DEBIT -> List.of(BOOKED_ADJUSTMENT, BANK_ERROR_CLAIMED);
            case PAYOUT_IN_TRANSIT, CLEARING_NOT_EXPLAINED, CASH_VARIANCE, SUSPENSE_AGED -> List.of();
        };
    }

    /** MATCHED_MANUALLY names the candidate it picks. */
    public static boolean requiresCandidate(ResolutionCode code) {
        return code == MATCHED_MANUALLY;
    }

    /** Adjustments and write-offs always need a second person; any other code once the amount reaches the threshold. */
    public static boolean requiresApproval(ResolutionCode code, long amountMinor, long approvalThresholdMinor) {
        return code == BOOKED_ADJUSTMENT || code == WRITE_OFF || Math.absExact(amountMinor) >= approvalThresholdMinor;
    }
}
