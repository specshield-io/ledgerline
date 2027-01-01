package com.specshield.ledgerline.domain.recon;

import com.specshield.ledgerline.domain.ledger.EntryType;
import com.specshield.ledgerline.domain.ledger.InvariantResult;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * The daily reconciliation report of one run, as plain values (ADR 0007, D10). {@link ReportMarkdown} renders it; the
 * API serves it as JSON. Lists are in the order the report shows them.
 *
 * @param rollForward MockPay's balance roll-forward, or null without a settlement file
 */
public record ReportDocument(
        ReportHeader header,
        List<ReportProof> proofs,
        ReportRollForward rollForward,
        List<ReportLayerResult> matchResults,
        long autoMatchRateCountBps,
        long autoMatchRateValueBps,
        List<ReportAgingRow> breaksByTypeAndAge,
        List<ReportItem> reconcilingItems,
        List<ReportOpenBreak> topOpenBreaks,
        List<ReportAdjustment> adjustments,
        List<InvariantResult> invariants,
        ReportSignOff signOff) {

    public ReportDocument {
        proofs = List.copyOf(proofs);
        matchResults = List.copyOf(matchResults);
        breaksByTypeAndAge = List.copyOf(breaksByTypeAndAge);
        reconcilingItems = List.copyOf(reconcilingItems);
        topOpenBreaks = List.copyOf(topOpenBreaks);
        adjustments = List.copyOf(adjustments);
        invariants = List.copyOf(invariants);
    }

    /** @param settlementFile null without a settlement file; {@code bankFile} likewise */
    public record ReportHeader(
            UUID runId,
            String scenario,
            String processorAccountId,
            LocalDate businessDate,
            String status,
            Instant generatedAt,
            ReportFileRef settlementFile,
            ReportBankFileRef bankFile) {}

    public record ReportFileRef(String name, String sha256, Instant receivedAt) {}

    public record ReportBankFileRef(
            String name,
            BankFormat format,
            String accountRef,
            LocalDate asOfDate,
            Integer asOfModifier,
            String sha256,
            Instant receivedAt) {}

    /**
     * One clearing account proven against its outside figure: unexplained = ledger + explained - external.
     *
     * @param externalMinor null while there is no outside figure (no file yet); {@code unexplainedMinor} likewise
     */
    public record ReportProof(
            String accountCode,
            String name,
            long ledgerBalanceMinor,
            String externalLabel,
            Long externalMinor,
            long explainedByOpenBreaksMinor,
            int openBreakCount,
            Long unexplainedMinor) {}

    public record ReportRollForward(
            long startingMinor, long activityMinor, long payoutsMinor, long endingMinor, boolean identityHolds) {}

    public record ReportLayerResult(
            BreakLayer layer,
            long eligibleCount,
            long autoMatchedCount,
            long autoMatchedMinor,
            long manualCount,
            long openBreakCount,
            long openBreakMinor) {}

    /** Open breaks of one type by aging bucket (business days): 0-1, 2-3, 4-7, 8-30 and >30. */
    public record ReportAgingRow(
            BreakType type, long days0to1, long days2to3, long days4to7, long days8to30, long over30) {

        public long total() {
            return days0to1 + days2to3 + days4to7 + days8to30 + over30;
        }
    }

    /** A timing difference or outstanding claim: CAPTURED_AFTER_CUTOFF, IN_TRANSIT, SUSPENSE or CLAIM_OUTSTANDING. */
    public record ReportItem(String kind, String ref, long amountMinor, LocalDate expectedBy) {}

    public record ReportOpenBreak(
            long id,
            BreakType type,
            Severity severity,
            BreakStatus status,
            String ref,
            long amountMinor,
            int ageBusinessDays,
            Instant slaDueAt) {}

    public record ReportAdjustment(
            long breakId,
            BreakType type,
            ResolutionCode resolutionCode,
            UUID entryId,
            EntryType entryType,
            long amountMinor,
            String proposedBy,
            Instant proposedAt,
            String approvedBy,
            Instant approvedAt) {}

    public record ReportSignOff(
            String preparedBy,
            Instant preparedAt,
            String reviewedBy,
            Instant reviewedAt,
            String reportSha256,
            boolean locked) {}
}
