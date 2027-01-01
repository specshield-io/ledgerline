package com.specshield.ledgerline.application;

import com.specshield.ledgerline.domain.ledger.InvariantResult;
import com.specshield.ledgerline.domain.recon.ReportDocument;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportAdjustment;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportAgingRow;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportHeader;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportItem;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportLayerResult;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportOpenBreak;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportProof;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportRollForward;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportSignOff;
import java.util.List;

/**
 * The daily reconciliation report of one run (ADR 0007, D10), the source of its JSON, Markdown and CSV. Its sections
 * are the plain records of {@link ReportDocument}, which the pure Markdown renderer takes.
 */
public record ReconReport(
        ReportHeader header,
        List<ReportProof> proofs,
        ReportRollForward processorRollForward,
        List<ReportLayerResult> matchResults,
        long autoMatchRateCountBps,
        long autoMatchRateValueBps,
        List<ReportAgingRow> breaksByTypeAndAge,
        List<ReportItem> reconcilingItems,
        List<ReportOpenBreak> topOpenBreaks,
        List<ReportAdjustment> adjustments,
        List<InvariantResult> invariants,
        ReportSignOff signOff) {

    public ReportDocument toDocument() {
        return new ReportDocument(
                header,
                proofs,
                processorRollForward,
                matchResults,
                autoMatchRateCountBps,
                autoMatchRateValueBps,
                breaksByTypeAndAge,
                reconcilingItems,
                topOpenBreaks,
                adjustments,
                invariants,
                signOff);
    }

    /** The same report with another sign-off, as frozen at review. */
    ReconReport withSignOff(ReportSignOff replacement) {
        return new ReconReport(
                header,
                proofs,
                processorRollForward,
                matchResults,
                autoMatchRateCountBps,
                autoMatchRateValueBps,
                breaksByTypeAndAge,
                reconcilingItems,
                topOpenBreaks,
                adjustments,
                invariants,
                replacement);
    }
}
