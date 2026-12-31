package com.specshield.ledgerline.application;

import com.specshield.ledgerline.domain.recon.ReportingCategory;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Port: where a processor's daily settlement files come from (ADR 0007, D6a and D6b). The only implementation is the
 * gated synthetic MockPay generator; there is no real processor behind it.
 */
public interface ProcessorSettlementSource {

    GeneratedSettlement generate(SettlementRequest request);

    /**
     * @param duplicateBalanceTransactionIds activity rows to write twice (a duplicate is a break to detect)
     */
    record SettlementRequest(
            String processorAccountId,
            LocalDate businessDate,
            long startingBalanceMinor,
            List<ProcessorActivity> activity,
            List<PayoutPlan> payouts,
            Set<String> duplicateBalanceTransactionIds) {

        public SettlementRequest {
            Objects.requireNonNull(processorAccountId, "processorAccountId");
            Objects.requireNonNull(businessDate, "businessDate");
            activity = List.copyOf(activity);
            payouts = List.copyOf(payouts);
            duplicateBalanceTransactionIds =
                    duplicateBalanceTransactionIds == null ? Set.of() : Set.copyOf(duplicateBalanceTransactionIds);
        }
    }

    /**
     * One balance transaction. Amounts are signed cents.
     *
     * @param payoutId the payout that settles it, or null when it is unsettled
     */
    record ProcessorActivity(
            String balanceTransactionId,
            ReportingCategory category,
            String paymentId,
            UUID orderId,
            long grossMinor,
            long feeMinor,
            Instant createdAt,
            String payoutId,
            String relatedPayoutId,
            String description) {}

    /**
     * @param amountOverrideMinor the payout amount to write instead of {@code -sum(net)} of its lines, or null
     */
    record PayoutPlan(String payoutId, Instant effectiveAt, String traceId, Long amountOverrideMinor) {}

    record GeneratedSettlement(String itemizedFileName, String itemizedCsv, String balanceCsv) {}
}
