package com.specshield.ledgerline.application;

import com.specshield.ledgerline.application.BreakStore.StoredBreak;
import com.specshield.ledgerline.domain.ledger.InvariantCode;
import com.specshield.ledgerline.domain.ledger.InvariantResult;
import com.specshield.ledgerline.domain.ledger.InvariantStatus;
import com.specshield.ledgerline.domain.recon.BreakStatus;
import com.specshield.ledgerline.domain.recon.MatchResult;
import com.specshield.ledgerline.domain.recon.MatchRule;
import com.specshield.ledgerline.domain.recon.PayoutStatus;
import com.specshield.ledgerline.domain.recon.ReportingCategory;
import com.specshield.ledgerline.domain.recon.SettlementLine;
import com.specshield.ledgerline.domain.recon.SettlementPayout;
import java.time.Instant;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The figures stored in {@code recon_runs.stats}, all longs. Eligible items are the deduplicated charge, refund, dispute
 * and payout-reversal lines plus the PAID payouts; auto-matched ones are the R1, R2 and R4 matches. Rates are integer
 * basis points, rounded down, and 0 when nothing is eligible.
 */
final class ReconStats {

    static final Set<ReportingCategory> L1_CATEGORIES = EnumSet.of(
            ReportingCategory.CHARGE,
            ReportingCategory.REFUND,
            ReportingCategory.DISPUTE,
            ReportingCategory.PAYOUT_REVERSAL);
    static final Set<MatchRule> AUTO_RULES = EnumSet.of(MatchRule.R1, MatchRule.R2, MatchRule.R4);

    private ReconStats() {}

    /** The inputs one run's figures are computed from. Instants are null when that file is missing. */
    record Inputs(
            int ledgerItems,
            List<SettlementLine> lines,
            List<SettlementPayout> payouts,
            int bankLines,
            List<MatchResult> matches,
            List<StoredBreak> breaks,
            List<InvariantResult> invariants,
            Instant settlementReceivedAt,
            Instant bankReceivedAt) {}

    static Map<String, Long> compute(Inputs in) {
        long eligibleCount = 0;
        long eligibleMinor = 0;
        Set<String> seen = new HashSet<>();
        for (SettlementLine line : in.lines()) {
            if (seen.add(line.balanceTransactionId()) && L1_CATEGORIES.contains(line.category())) {
                eligibleCount++;
                eligibleMinor = Math.addExact(eligibleMinor, Math.absExact(line.netMinor()));
            }
        }
        for (SettlementPayout payout : in.payouts()) {
            if (payout.status() == PayoutStatus.PAID) {
                eligibleCount++;
                eligibleMinor = Math.addExact(eligibleMinor, payout.amountMinor());
            }
        }
        long matchedCount = 0;
        long matchedMinor = 0;
        for (MatchResult match : in.matches()) {
            if (AUTO_RULES.contains(match.rule())) {
                matchedCount++;
                matchedMinor = Math.addExact(matchedMinor, Math.absExact(match.amountMinor()));
            }
        }
        long openBreaks = 0;
        long openMinor = 0;
        long inTransitMinor = 0;
        for (StoredBreak b : in.breaks()) {
            if (b.status().isOpen()) {
                openBreaks++;
                openMinor = Math.addExact(openMinor, b.amountMinor());
            }
            if (b.status() == BreakStatus.IN_TRANSIT) {
                inTransitMinor = Math.addExact(inTransitMinor, b.amountMinor());
            }
        }
        Map<String, Long> stats = new LinkedHashMap<>();
        stats.put("ledgerItems", (long) in.ledgerItems());
        stats.put("settlementLines", (long) in.lines().size());
        stats.put("bankLines", (long) in.bankLines());
        stats.put("eligibleCount", eligibleCount);
        stats.put("eligibleMinor", eligibleMinor);
        stats.put("autoMatchedCount", matchedCount);
        stats.put("autoMatchedMinor", matchedMinor);
        stats.put("autoMatchRateCountBps", bps(matchedCount, eligibleCount));
        stats.put("autoMatchRateValueBps", bps(matchedMinor, eligibleMinor));
        stats.put("openBreaks", openBreaks);
        stats.put("openBreaksMinor", openMinor);
        stats.put("inTransitMinor", inTransitMinor);
        stats.put("unexplainedProcessorMinor", unexplained(in.invariants(), InvariantCode.PROCESSOR_RECEIVABLE_TIES));
        stats.put("unexplainedInTransitMinor", unexplained(in.invariants(), InvariantCode.IN_TRANSIT_TIES));
        stats.put("unexplainedCashMinor", unexplained(in.invariants(), InvariantCode.CASH_TIES_TO_BANK));
        stats.put("invariantsPassed", count(in.invariants(), InvariantStatus.PASS));
        stats.put("invariantsFailed", count(in.invariants(), InvariantStatus.FAIL));
        stats.put("invariantsNotApplicable", count(in.invariants(), InvariantStatus.NOT_APPLICABLE));
        stats.put("settlementReceivedAtEpochMs", epochMs(in.settlementReceivedAt()));
        stats.put("bankReceivedAtEpochMs", epochMs(in.bankReceivedAt()));
        return stats;
    }

    /** floor(10000 * part / whole), 0 when whole is 0. */
    static long bps(long part, long whole) {
        return whole == 0 ? 0 : Math.multiplyExact(part, 10_000L) / whole;
    }

    /** What the ledger shows minus the outside figure (0 while the invariant is not applicable). */
    private static long unexplained(List<InvariantResult> results, InvariantCode code) {
        for (InvariantResult r : results) {
            if (r.code() == code && r.status() != InvariantStatus.NOT_APPLICABLE) {
                return Math.subtractExact(r.actualMinor(), r.expectedMinor());
            }
        }
        return 0;
    }

    private static long count(List<InvariantResult> results, InvariantStatus status) {
        return results.stream().filter(r -> r.status() == status).count();
    }

    private static long epochMs(Instant at) {
        return at == null ? 0 : at.toEpochMilli();
    }
}
