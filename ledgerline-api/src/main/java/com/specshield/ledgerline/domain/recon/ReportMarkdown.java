package com.specshield.ledgerline.domain.recon;

import com.specshield.ledgerline.domain.ledger.InvariantCode;
import com.specshield.ledgerline.domain.ledger.InvariantResult;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Set;

/**
 * Renders a {@link ReportDocument} as Markdown. Deterministic: the document's order is kept, money goes through
 * {@link MinorUnits#usd(long)}, rates through {@link MinorUnits#percent(long)}, instants as ISO-8601 UTC, and nothing
 * depends on the locale. The same document always gives the same bytes, which is what the reviewer's SHA-256 covers.
 */
public final class ReportMarkdown {

    public static final String DISCLAIMER = "Synthetic demo data. Not a production payment system.";
    static final String NONE = "None.";
    static final String DASH = "—";

    /** Invariants whose figures are cents; the others count offending items. */
    static final Set<InvariantCode> MONEY_INVARIANTS = EnumSet.of(
            InvariantCode.TRIAL_BALANCE_ZERO,
            InvariantCode.PROCESSOR_RECEIVABLE_TIES,
            InvariantCode.IN_TRANSIT_TIES,
            InvariantCode.CASH_TIES_TO_BANK);

    private ReportMarkdown() {}

    public static String render(ReportDocument d) {
        StringBuilder md = new StringBuilder();
        ReportDocument.ReportHeader h = d.header();
        md.append("# Ledgerline daily reconciliation — ")
                .append(h.processorAccountId())
                .append(" — business date ")
                .append(h.businessDate())
                .append("\n\n");
        md.append(DISCLAIMER).append("\n\n");
        md.append("Run `")
                .append(h.runId())
                .append("` · scenario `")
                .append(h.scenario() == null ? DASH : h.scenario())
                .append("` · status ")
                .append(h.status())
                .append(" · generated ")
                .append(h.generatedAt())
                .append("\n\n");
        if (h.settlementFile() == null) {
            md.append("- Settlement file: none\n");
        } else {
            ReportDocument.ReportFileRef f = h.settlementFile();
            md.append("- Settlement file: `")
                    .append(f.name())
                    .append("`, SHA-256 `")
                    .append(f.sha256())
                    .append("`, received ")
                    .append(f.receivedAt())
                    .append('\n');
        }
        if (h.bankFile() == null) {
            md.append("- Bank statement: none\n");
        } else {
            ReportDocument.ReportBankFileRef b = h.bankFile();
            md.append("- Bank statement: `")
                    .append(b.name())
                    .append("`, ")
                    .append(b.format())
                    .append(", account ")
                    .append(b.accountRef())
                    .append(", as of ")
                    .append(b.asOfDate())
                    .append(b.asOfModifier() == null ? "" : ", as-of modifier " + b.asOfModifier())
                    .append(", SHA-256 `")
                    .append(b.sha256())
                    .append("`, received ")
                    .append(b.receivedAt())
                    .append('\n');
        }

        proofs(md, d);
        rollForward(md, d.rollForward());
        matchResults(md, d);
        aging(md, d);
        items(md, d);
        topBreaks(md, d);
        adjustments(md, d);
        invariants(md, d);
        signOff(md, d.signOff());
        return md.toString();
    }

    private static void section(StringBuilder md, String title) {
        md.append("\n## ").append(title).append("\n\n");
    }

    private static void proofs(StringBuilder md, ReportDocument d) {
        section(md, "1. Three-way proof");
        md.append("| Account | Ledger balance | Outside figure | Outside amount | Explained by open breaks |")
                .append(" Open breaks | Unexplained |\n");
        md.append("|---|---:|---|---:|---:|---:|---:|\n");
        boolean tied = true;
        for (ReportDocument.ReportProof p : d.proofs()) {
            md.append("| ")
                    .append(p.accountCode())
                    .append(' ')
                    .append(p.name())
                    .append(" | ")
                    .append(MinorUnits.usd(p.ledgerBalanceMinor()))
                    .append(" | ")
                    .append(p.externalLabel())
                    .append(" | ")
                    .append(money(p.externalMinor()))
                    .append(" | ")
                    .append(MinorUnits.usd(p.explainedByOpenBreaksMinor()))
                    .append(" | ")
                    .append(p.openBreakCount())
                    .append(" | ")
                    .append(money(p.unexplainedMinor()))
                    .append(" |\n");
            tied &= p.unexplainedMinor() == null || p.unexplainedMinor() == 0;
        }
        md.append('\n')
                .append(
                        tied
                                ? "Every difference on the clearing accounts is explained by an open break: unexplained "
                                        + MinorUnits.usd(0) + "."
                                : "Some difference on a clearing account is not explained by any open break.")
                .append('\n');
    }

    private static void rollForward(StringBuilder md, ReportDocument.ReportRollForward r) {
        section(md, "2. MockPay balance roll-forward");
        if (r == null) {
            md.append("No settlement file.\n");
            return;
        }
        md.append(
                "| Starting balance | Activity | Payouts | Ending balance | Starting + activity − payouts = ending |\n");
        md.append("|---:|---:|---:|---:|---|\n");
        md.append("| ")
                .append(MinorUnits.usd(r.startingMinor()))
                .append(" | ")
                .append(MinorUnits.usd(r.activityMinor()))
                .append(" | ")
                .append(MinorUnits.usd(r.payoutsMinor()))
                .append(" | ")
                .append(MinorUnits.usd(r.endingMinor()))
                .append(" | ")
                .append(r.identityHolds() ? "holds" : "does not hold")
                .append(" |\n");
    }

    private static void matchResults(StringBuilder md, ReportDocument d) {
        section(md, "3. Match results");
        md.append("| Layer | Eligible | Auto-matched | Auto-matched amount | Manual | Open breaks | Open amount |\n");
        md.append("|---|---:|---:|---:|---:|---:|---:|\n");
        for (ReportDocument.ReportLayerResult l : d.matchResults()) {
            md.append("| ")
                    .append(l.layer())
                    .append(" | ")
                    .append(l.eligibleCount())
                    .append(" | ")
                    .append(l.autoMatchedCount())
                    .append(" | ")
                    .append(MinorUnits.usd(l.autoMatchedMinor()))
                    .append(" | ")
                    .append(l.manualCount())
                    .append(" | ")
                    .append(l.openBreakCount())
                    .append(" | ")
                    .append(MinorUnits.usd(l.openBreakMinor()))
                    .append(" |\n");
        }
        md.append("\nAuto-match rate: ")
                .append(MinorUnits.percent(d.autoMatchRateCountBps()))
                .append(" by count, ")
                .append(MinorUnits.percent(d.autoMatchRateValueBps()))
                .append(" by value.\n");
    }

    private static void aging(StringBuilder md, ReportDocument d) {
        section(md, "4. Breaks by type and age");
        if (d.breaksByTypeAndAge().isEmpty()) {
            md.append("No open breaks.\n");
            return;
        }
        md.append("Open breaks by age in business days.\n\n");
        md.append("| Type | 0-1 | 2-3 | 4-7 | 8-30 | >30 | Total |\n");
        md.append("|---|---:|---:|---:|---:|---:|---:|\n");
        for (ReportDocument.ReportAgingRow r : d.breaksByTypeAndAge()) {
            md.append("| `")
                    .append(r.type())
                    .append("` | ")
                    .append(r.days0to1())
                    .append(" | ")
                    .append(r.days2to3())
                    .append(" | ")
                    .append(r.days4to7())
                    .append(" | ")
                    .append(r.days8to30())
                    .append(" | ")
                    .append(r.over30())
                    .append(" | ")
                    .append(r.total())
                    .append(" |\n");
        }
    }

    private static void items(StringBuilder md, ReportDocument d) {
        section(md, "5. Reconciling items");
        if (d.reconcilingItems().isEmpty()) {
            md.append(NONE).append('\n');
            return;
        }
        md.append("| Kind | Reference | Amount | Expected by |\n");
        md.append("|---|---|---:|---|\n");
        for (ReportDocument.ReportItem i : d.reconcilingItems()) {
            md.append("| ")
                    .append(i.kind())
                    .append(" | `")
                    .append(i.ref())
                    .append("` | ")
                    .append(MinorUnits.usd(i.amountMinor()))
                    .append(" | ")
                    .append(i.expectedBy() == null ? DASH : i.expectedBy().toString())
                    .append(" |\n");
        }
    }

    private static void topBreaks(StringBuilder md, ReportDocument d) {
        section(md, "6. Top 10 open breaks");
        if (d.topOpenBreaks().isEmpty()) {
            md.append("No open breaks.\n");
            return;
        }
        md.append("| Break | Type | Severity | Status | Reference | Amount | Age (business days) | SLA due |\n");
        md.append("|---:|---|---|---|---|---:|---:|---|\n");
        for (ReportDocument.ReportOpenBreak b : d.topOpenBreaks()) {
            md.append("| ")
                    .append(b.id())
                    .append(" | `")
                    .append(b.type())
                    .append("` | ")
                    .append(b.severity())
                    .append(" | ")
                    .append(b.status())
                    .append(" | ")
                    .append(b.ref() == null ? DASH : "`" + b.ref() + "`")
                    .append(" | ")
                    .append(MinorUnits.usd(b.amountMinor()))
                    .append(" | ")
                    .append(b.ageBusinessDays())
                    .append(" | ")
                    .append(b.slaDueAt())
                    .append(" |\n");
        }
    }

    private static void adjustments(StringBuilder md, ReportDocument d) {
        section(md, "7. Adjustments and write-offs");
        if (d.adjustments().isEmpty()) {
            md.append(NONE).append('\n');
            return;
        }
        md.append("| Break | Type | Resolution | Entry | Amount | Proposed by | Approved by |\n");
        md.append("|---:|---|---|---|---:|---|---|\n");
        for (ReportDocument.ReportAdjustment a : d.adjustments()) {
            md.append("| ")
                    .append(a.breakId())
                    .append(" | `")
                    .append(a.type())
                    .append("` | ")
                    .append(a.resolutionCode())
                    .append(" | ")
                    .append(a.entryType() == null ? DASH : a.entryType().toString())
                    .append(" | ")
                    .append(MinorUnits.usd(a.amountMinor()))
                    .append(" | ")
                    .append(person(a.proposedBy(), a.proposedAt()))
                    .append(" | ")
                    .append(person(a.approvedBy(), a.approvedAt()))
                    .append(" |\n");
        }
    }

    private static void invariants(StringBuilder md, ReportDocument d) {
        section(md, "8. Ledger invariants");
        md.append("| Code | Check | Status | Expected | Actual |\n");
        md.append("|---|---|---|---:|---:|\n");
        for (InvariantResult r : d.invariants()) {
            boolean money = MONEY_INVARIANTS.contains(r.code());
            md.append("| ")
                    .append(r.code().id())
                    .append(" | ")
                    .append(r.code().title())
                    .append(" | ")
                    .append(r.status())
                    .append(" | ")
                    .append(figure(r.expectedMinor(), money))
                    .append(" | ")
                    .append(figure(r.actualMinor(), money))
                    .append(" |\n");
        }
    }

    private static void signOff(StringBuilder md, ReportDocument.ReportSignOff s) {
        section(md, "9. Sign-off");
        md.append("| Role | Who | When |\n");
        md.append("|---|---|---|\n");
        md.append("| Preparer | ")
                .append(s.preparedBy() == null ? DASH : s.preparedBy())
                .append(" | ")
                .append(s.preparedAt() == null ? DASH : s.preparedAt().toString())
                .append(" |\n");
        md.append("| Reviewer | ")
                .append(s.reviewedBy() == null ? DASH : s.reviewedBy())
                .append(" | ")
                .append(s.reviewedAt() == null ? DASH : s.reviewedAt().toString())
                .append(" |\n\n");
        md.append(
                        s.reviewedBy() == null
                                ? "Not reviewed yet: this report is rendered live and may change."
                                : "Reviewed: this text is frozen. Its SHA-256 is returned in the X-Report-SHA256 header"
                                        + " and in the JSON report's sign-off.")
                .append('\n');
    }

    private static String money(Long minor) {
        return minor == null ? DASH : MinorUnits.usd(minor);
    }

    private static String figure(Long value, boolean money) {
        if (value == null) {
            return DASH;
        }
        return money ? MinorUnits.usd(value) : Long.toString(value);
    }

    private static String person(String who, Instant at) {
        return who == null ? DASH : who + " (" + at + ")";
    }
}
