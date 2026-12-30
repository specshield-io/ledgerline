package com.specshield.ledgerline.application;

import com.specshield.ledgerline.domain.ledger.InvariantResult;
import com.specshield.ledgerline.domain.ledger.LedgerFigures;
import com.specshield.ledgerline.domain.ledger.LedgerInvariants;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Gathers the ledger figures for one processor account and evaluates invariants I1 to I10 (ADR 0007, D11). */
@Service
public class LedgerInvariantService {

    private final LedgerQueries queries;

    public LedgerInvariantService(LedgerQueries queries) {
        this.queries = queries;
    }

    /** All figures are read in one read-only transaction, so they describe one consistent snapshot. */
    @Transactional(readOnly = true)
    public List<InvariantResult> evaluate(String processorAccountId) {
        long[] totals = queries.totalDebitsCredits();
        LedgerFigures figures = new LedgerFigures(
                queries.unbalancedEntryIds(),
                queries.entriesWithBadLines(),
                queries.appendOnlyTriggersPresent(),
                totals[0],
                totals[1],
                queries.paidOrdersWithoutSingleCapture(),
                queries.ordersRefundedBeyondCapture(),
                queries.accountBalances(processorAccountId),
                openBreakEffects(processorAccountId),
                processorEndingBalance(processorAccountId),
                unmatchedPaidPayouts(processorAccountId),
                bankClosingLedger(processorAccountId),
                agedSuspenseRefs(processorAccountId));
        return LedgerInvariants.evaluate(figures);
    }

    // TODO(step 7 of the recon build): sum ledger_effects of the open recon_breaks for this account.
    private Map<String, Long> openBreakEffects(String processorAccountId) {
        return Map.of();
    }

    // TODO(step 6 of the recon build): MockPay's ending balance from the latest settlement file.
    private Long processorEndingBalance(String processorAccountId) {
        return null;
    }

    // TODO(step 6 of the recon build): PAID settlement payouts without a matched bank deposit.
    private Long unmatchedPaidPayouts(String processorAccountId) {
        return null;
    }

    // TODO(step 6 of the recon build): closing ledger balance of the latest bank statement.
    private Long bankClosingLedger(String processorAccountId) {
        return null;
    }

    // TODO(step 7 of the recon build): suspense items (1900) older than their SLA.
    private List<String> agedSuspenseRefs(String processorAccountId) {
        return List.of();
    }
}
