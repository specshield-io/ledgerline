package com.specshield.ledgerline.domain.recon;

import static org.assertj.core.api.Assertions.assertThat;

import com.specshield.ledgerline.domain.ledger.EntryType;
import com.specshield.ledgerline.domain.ledger.InvariantCode;
import com.specshield.ledgerline.domain.ledger.InvariantResult;
import com.specshield.ledgerline.domain.ledger.InvariantStatus;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportAdjustment;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportAgingRow;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportBankFileRef;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportFileRef;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportHeader;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportItem;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportLayerResult;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportOpenBreak;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportProof;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportRollForward;
import com.specshield.ledgerline.domain.recon.ReportDocument.ReportSignOff;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ReportMarkdownTest {

    static final UUID RUN = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-000000000a01");
    static final Instant AT = Instant.parse("2026-12-28T15:00:00Z");
    static final LocalDate D = LocalDate.parse("2026-12-24");

    static ReportDocument full(ReportSignOff signOff, long unexplained) {
        return new ReportDocument(
                new ReportHeader(
                        RUN,
                        "bad-day",
                        "mp_acct_7f3a9c21",
                        D,
                        "COMPLETED",
                        AT,
                        new ReportFileRef("s.csv", "ab".repeat(32), AT),
                        new ReportBankFileRef("b.bai2", BankFormat.BAI2, "000123456789", D, 2, "cd".repeat(32), AT)),
                List.of(
                        new ReportProof(
                                "1100", "Processor Receivable", 75_721, "MockPay ending balance", 74_787L, -934, 8, 0L),
                        new ReportProof("1000", "Cash", 1_873_607, "Bank closing", 1_917_549L, 43_942, 3, unexplained)),
                new ReportRollForward(0, 508_225, 433_438, 74_787, true),
                List.of(new ReportLayerResult(BreakLayer.L1, 44, 36, 446_497, 1, 9, 104_139)),
                7916,
                5,
                List.of(new ReportAgingRow(BreakType.FEE_MISMATCH, 1, 2, 3, 4, 5)),
                List.of(
                        new ReportItem("SUSPENSE", "bank line 2", 25_000, LocalDate.parse("2026-12-29")),
                        new ReportItem("CLAIM_OUTSTANDING", "break 4", 11, null)),
                List.of(
                        new ReportOpenBreak(
                                9,
                                BreakType.PAYOUT_REVERSAL_NOT_BOOKED,
                                Severity.SEV1,
                                BreakStatus.OPEN,
                                "po_x",
                                37_389,
                                0,
                                AT),
                        new ReportOpenBreak(
                                16,
                                BreakType.UNEXPECTED_BANK_DEBIT,
                                Severity.SEV2,
                                BreakStatus.OPEN,
                                null,
                                3_500,
                                2,
                                AT)),
                List.of(
                        new ReportAdjustment(
                                3,
                                BreakType.AMOUNT_MISMATCH,
                                ResolutionCode.WRITE_OFF,
                                UUID.randomUUID(),
                                EntryType.WRITE_OFF,
                                485,
                                "operator:a",
                                AT,
                                "operator:b",
                                AT),
                        new ReportAdjustment(
                                4,
                                BreakType.FEE_MISMATCH,
                                ResolutionCode.BOOKED_ADJUSTMENT,
                                UUID.randomUUID(),
                                null,
                                0,
                                "operator:a",
                                AT,
                                null,
                                null)),
                List.of(
                        new InvariantResult(InvariantCode.ENTRY_BALANCED, InvariantStatus.PASS, 0L, 0L, "d", List.of()),
                        new InvariantResult(
                                InvariantCode.APPEND_ONLY_ENFORCED, InvariantStatus.PASS, null, null, "d", List.of()),
                        new InvariantResult(
                                InvariantCode.CASH_TIES_TO_BANK,
                                InvariantStatus.FAIL,
                                123_456_789L,
                                -5L,
                                "d",
                                List.of())),
                signOff);
    }

    static ReportSignOff unsigned() {
        return new ReportSignOff(null, null, null, null, null, false);
    }

    @Test
    @DisplayName("the report has its title, the synthetic-data line and the nine numbered sections in order")
    void structure() {
        String md = ReportMarkdown.render(full(unsigned(), 0));
        List<String> lines = md.lines().toList();

        assertThat(lines.get(0))
                .isEqualTo("# Ledgerline daily reconciliation — mp_acct_7f3a9c21 — business date 2026-12-24");
        assertThat(lines.get(2)).isEqualTo("Synthetic demo data. Not a production payment system.");
        assertThat(lines.stream().filter(l -> l.startsWith("## ")))
                .containsExactly(
                        "## 1. Three-way proof",
                        "## 2. MockPay balance roll-forward",
                        "## 3. Match results",
                        "## 4. Breaks by type and age",
                        "## 5. Reconciling items",
                        "## 6. Top 10 open breaks",
                        "## 7. Adjustments and write-offs",
                        "## 8. Ledger invariants",
                        "## 9. Sign-off");
        assertThat(md).isEqualTo(ReportMarkdown.render(full(unsigned(), 0)));
    }

    @Test
    @DisplayName("every section renders its rows: money in USD, rates in percent, counts as numbers")
    void rows() {
        String md = ReportMarkdown.render(full(unsigned(), 0));

        assertThat(md)
                .contains("Run `" + RUN + "` · scenario `bad-day` · status COMPLETED · generated 2026-12-28T15:00:00Z")
                .contains(
                        "- Settlement file: `s.csv`, SHA-256 `" + "ab".repeat(32) + "`, received 2026-12-28T15:00:00Z")
                .contains("- Bank statement: `b.bai2`, BAI2, account 000123456789, as of 2026-12-24, as-of modifier 2,"
                        + " SHA-256 `" + "cd".repeat(32) + "`, received 2026-12-28T15:00:00Z")
                .contains(
                        "| 1100 Processor Receivable | $757.21 | MockPay ending balance | $747.87 | -$9.34 | 8 | $0.00 |")
                .contains("| 1000 Cash | $18,736.07 | Bank closing | $19,175.49 | $439.42 | 3 | $0.00 |")
                .contains("unexplained $0.00.")
                .contains("| $0.00 | $5,082.25 | $4,334.38 | $747.87 | holds |")
                .contains("| L1 | 44 | 36 | $4,464.97 | 1 | 9 | $1,041.39 |")
                .contains("Auto-match rate: 79.16% by count, 0.05% by value.")
                .contains("| `FEE_MISMATCH` | 1 | 2 | 3 | 4 | 5 | 15 |")
                .contains("| SUSPENSE | `bank line 2` | $250.00 | 2026-12-29 |")
                .contains("| CLAIM_OUTSTANDING | `break 4` | $0.11 | — |")
                .contains(
                        "| 9 | `PAYOUT_REVERSAL_NOT_BOOKED` | SEV1 | OPEN | `po_x` | $373.89 | 0 | 2026-12-28T15:00:00Z |")
                .contains("| 16 | `UNEXPECTED_BANK_DEBIT` | SEV2 | OPEN | — | $35.00 | 2 | 2026-12-28T15:00:00Z |")
                .contains(
                        "| 3 | `AMOUNT_MISMATCH` | WRITE_OFF | WRITE_OFF | $4.85 | operator:a (2026-12-28T15:00:00Z) |"
                                + " operator:b (2026-12-28T15:00:00Z) |")
                .contains(
                        "| 4 | `FEE_MISMATCH` | BOOKED_ADJUSTMENT | — | $0.00 | operator:a (2026-12-28T15:00:00Z) | — |")
                .contains("| I1 | Every entry balances | PASS | 0 | 0 |")
                .contains("| I3 | The journal is append-only | PASS | — | — |")
                .contains("| I9 | Cash ties to the bank | FAIL | $1,234,567.89 | -$0.05 |")
                .contains("| Preparer | — | — |")
                .contains("| Reviewer | — | — |")
                .contains("Not reviewed yet");
    }

    @Test
    @DisplayName("a signed report names preparer and reviewer; an unexplained difference is called out")
    void signedAndUnexplained() {
        String md = ReportMarkdown.render(full(new ReportSignOff("operator:a", AT, "operator:b", AT, null, true), 100));

        assertThat(md)
                .contains("| Preparer | operator:a | 2026-12-28T15:00:00Z |")
                .contains("| Reviewer | operator:b | 2026-12-28T15:00:00Z |")
                .contains("Reviewed: this text is frozen.")
                .contains("| $1.00 |")
                .contains("Some difference on a clearing account is not explained by any open break.")
                .doesNotContain("Not reviewed yet");
    }

    @Test
    @DisplayName("a run without files or breaks renders every empty section plainly")
    void empty() {
        ReportDocument d = new ReportDocument(
                new ReportHeader(RUN, null, "mp_acct_1", D, "RUNNING", AT, null, null),
                List.of(new ReportProof("1100", "Processor Receivable", 0, "MockPay ending balance", null, 0, 0, null)),
                null,
                List.of(),
                0,
                0,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                unsigned());

        String md = ReportMarkdown.render(d);

        assertThat(md)
                .contains("scenario `—`")
                .contains("- Settlement file: none")
                .contains("- Bank statement: none")
                .contains("| 1100 Processor Receivable | $0.00 | MockPay ending balance | — | $0.00 | 0 | — |")
                .contains("unexplained $0.00.")
                .contains("No settlement file.")
                .contains("No open breaks.")
                .contains("## 5. Reconciling items\n\nNone.")
                .contains("## 7. Adjustments and write-offs\n\nNone.");
        ReportDocument noModifier = new ReportDocument(
                new ReportHeader(
                        RUN,
                        "x",
                        "mp_acct_1",
                        D,
                        "COMPLETED",
                        AT,
                        null,
                        new ReportBankFileRef("b.csv", BankFormat.CSV, "000123456789", D, null, "ef".repeat(32), AT)),
                List.of(),
                new ReportRollForward(1, 1, 1, 2, false),
                List.of(),
                0,
                0,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                unsigned());
        assertThat(ReportMarkdown.render(noModifier))
                .contains("`b.csv`, CSV, account 000123456789, as of 2026-12-24, SHA-256")
                .contains("| does not hold |");
    }

    @Test
    @DisplayName("USD amounts group thousands with a leading minus; basis points are percentages")
    void formats() {
        assertThat(MinorUnits.usd(0)).isEqualTo("$0.00");
        assertThat(MinorUnits.usd(5)).isEqualTo("$0.05");
        assertThat(MinorUnits.usd(-5)).isEqualTo("-$0.05");
        assertThat(MinorUnits.usd(99_999)).isEqualTo("$999.99");
        assertThat(MinorUnits.usd(100_000)).isEqualTo("$1,000.00");
        assertThat(MinorUnits.usd(-123_456_789)).isEqualTo("-$1,234,567.89");
        assertThat(MinorUnits.usd(10_000_000_000L)).isEqualTo("$100,000,000.00");
        assertThat(MinorUnits.percent(9375)).isEqualTo("93.75%");
        assertThat(MinorUnits.percent(10_000)).isEqualTo("100.00%");
        assertThat(MinorUnits.percent(5)).isEqualTo("0.05%");
        assertThat(MinorUnits.percent(-150)).isEqualTo("-1.50%");
        assertThat(new ReportAgingRow(BreakType.FEE_MISMATCH, 1, 1, 1, 1, 1).total())
                .isEqualTo(5);
    }

    @Test
    @DisplayName("the CSV has its header and one row per break, nullable fields empty")
    void csv() {
        String csv = ReportCsv.render(List.of(
                new ReportCsv.Row(
                        1,
                        BreakLayer.L1,
                        BreakType.FEE_MISMATCH,
                        Severity.SEV3,
                        BreakStatus.RESOLVED,
                        OwnerTeam.ACCOUNTING,
                        UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-7f3a9c210001"),
                        "mp_1",
                        "po_1",
                        175L,
                        186L,
                        11,
                        AT,
                        0,
                        "0-1",
                        AT,
                        ResolutionCode.BOOKED_ADJUSTMENT,
                        "operator:a",
                        "operator:b"),
                new ReportCsv.Row(
                        2,
                        BreakLayer.L2,
                        BreakType.UNEXPECTED_BANK_DEBIT,
                        Severity.SEV2,
                        BreakStatus.OPEN,
                        OwnerTeam.PAYMENTS_OPS,
                        null,
                        null,
                        null,
                        null,
                        -3500L,
                        3500,
                        AT,
                        4,
                        "4-7",
                        AT,
                        null,
                        null,
                        null)));

        assertThat(csv.lines().toList())
                .containsExactly(
                        ReportCsv.HEADER,
                        "1,L1,FEE_MISMATCH,SEV3,RESOLVED,ACCOUNTING,0194a1b2-c3d4-7e5f-8a6b-7f3a9c210001,mp_1,po_1,1.75,1.86,"
                                + "0.11,2026-12-28T15:00:00Z,0,0-1,2026-12-28T15:00:00Z,BOOKED_ADJUSTMENT,operator:a,operator:b",
                        "2,L2,UNEXPECTED_BANK_DEBIT,SEV2,OPEN,PAYMENTS_OPS,,,,,-35.00,35.00,2026-12-28T15:00:00Z,4,4-7,"
                                + "2026-12-28T15:00:00Z,,,");
    }
}
