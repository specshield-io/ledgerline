package com.specshield.ledgerline.domain.recon;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The report's break list as CSV, one row per break, amounts as signed decimals with two places. */
public final class ReportCsv {

    public static final String HEADER = "break_id,layer,break_type,severity,status,owner_team,order_id,payment_id,"
            + "payout_id,expected,actual,amount,opened_at,age_business_days,aging_bucket,sla_due_at,resolution_code,"
            + "proposed_by,approved_by";

    /** One break as the CSV shows it; nullable fields are written empty. */
    public record Row(
            long breakId,
            BreakLayer layer,
            BreakType type,
            Severity severity,
            BreakStatus status,
            OwnerTeam ownerTeam,
            UUID orderId,
            String paymentId,
            String payoutId,
            Long expectedMinor,
            Long actualMinor,
            long amountMinor,
            Instant openedAt,
            int ageBusinessDays,
            String agingBucket,
            Instant slaDueAt,
            ResolutionCode resolutionCode,
            String proposedBy,
            String approvedBy) {}

    private ReportCsv() {}

    public static String render(List<Row> rows) {
        StringBuilder sb = new StringBuilder(HEADER).append('\n');
        for (Row r : rows) {
            sb.append(Csv.row(
                    Long.toString(r.breakId()),
                    r.layer().name(),
                    r.type().name(),
                    r.severity().name(),
                    r.status().name(),
                    r.ownerTeam().name(),
                    r.orderId() == null ? null : r.orderId().toString(),
                    r.paymentId(),
                    r.payoutId(),
                    r.expectedMinor() == null ? null : MinorUnits.format(r.expectedMinor()),
                    r.actualMinor() == null ? null : MinorUnits.format(r.actualMinor()),
                    MinorUnits.format(r.amountMinor()),
                    r.openedAt().toString(),
                    Integer.toString(r.ageBusinessDays()),
                    r.agingBucket(),
                    r.slaDueAt().toString(),
                    r.resolutionCode() == null ? null : r.resolutionCode().name(),
                    r.proposedBy(),
                    r.approvedBy()));
        }
        return sb.toString();
    }
}
