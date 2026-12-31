package com.specshield.ledgerline.domain.recon;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Objects;
import java.util.Set;

/**
 * Business days for the synthetic bank (ADR 0007, D5): Monday to Friday, except the configured holidays. Dates are UTC
 * calendar dates.
 */
public record BusinessCalendar(Set<LocalDate> holidays) {

    public BusinessCalendar {
        holidays = holidays == null ? Set.of() : Set.copyOf(holidays);
    }

    public boolean isBusinessDay(LocalDate date) {
        DayOfWeek day = date.getDayOfWeek();
        return day != DayOfWeek.SATURDAY && day != DayOfWeek.SUNDAY && !holidays.contains(date);
    }

    /** The first business day strictly after {@code date}. */
    public LocalDate nextBusinessDay(LocalDate date) {
        LocalDate next = date.plusDays(1);
        while (!isBusinessDay(next)) {
            next = next.plusDays(1);
        }
        return next;
    }

    /** The last business day strictly before {@code date}. */
    public LocalDate previousBusinessDay(LocalDate date) {
        LocalDate previous = date.minusDays(1);
        while (!isBusinessDay(previous)) {
            previous = previous.minusDays(1);
        }
        return previous;
    }

    /** {@code n} business days after {@code date} (before it when {@code n} is negative); {@code date} itself for 0. */
    public LocalDate plusBusinessDays(LocalDate date, int n) {
        Objects.requireNonNull(date, "date");
        LocalDate result = date;
        for (int remaining = n; remaining > 0; remaining--) {
            result = nextBusinessDay(result);
        }
        for (int remaining = n; remaining < 0; remaining++) {
            result = previousBusinessDay(result);
        }
        return result;
    }

    /**
     * The number of business days {@code d} with {@code a < d <= b}; negative when {@code b} is before {@code a}. A
     * payout expected on Monday that arrives on Wednesday is 2 business days late.
     */
    public int businessDaysBetween(LocalDate a, LocalDate b) {
        if (b.isBefore(a)) {
            return -businessDaysBetween(b, a);
        }
        int count = 0;
        for (LocalDate d = a.plusDays(1); !d.isAfter(b); d = d.plusDays(1)) {
            if (isBusinessDay(d)) {
                count++;
            }
        }
        return count;
    }
}
