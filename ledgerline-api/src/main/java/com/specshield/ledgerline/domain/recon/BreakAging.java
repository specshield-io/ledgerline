package com.specshield.ledgerline.domain.recon;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

/** How old a break is, in business days, and its aging bucket (ADR 0007, D9): 0-1, 2-3, 4-7, 8-30 and >30. */
public final class BreakAging {

    private BreakAging() {}

    /** Business days from the day the break opened to {@code asOf} (UTC dates), never negative. */
    public static int ageBusinessDays(Instant openedAt, Instant asOf, BusinessCalendar calendar) {
        LocalDate opened = LocalDate.ofInstant(openedAt, ZoneOffset.UTC);
        LocalDate today = LocalDate.ofInstant(asOf, ZoneOffset.UTC);
        return Math.max(0, calendar.businessDaysBetween(opened, today));
    }

    public static String bucket(int ageBusinessDays) {
        if (ageBusinessDays <= 1) {
            return "0-1";
        }
        if (ageBusinessDays <= 3) {
            return "2-3";
        }
        if (ageBusinessDays <= 7) {
            return "4-7";
        }
        return ageBusinessDays <= 30 ? "8-30" : ">30";
    }

    /** An open break is breached once now is after its SLA; a closed one if it closed after it. */
    public static boolean slaBreached(BreakStatus status, Instant slaDueAt, Instant resolvedAt, Instant now) {
        Instant end = status.isOpen() || resolvedAt == null ? now : resolvedAt;
        return end.isAfter(slaDueAt);
    }
}
