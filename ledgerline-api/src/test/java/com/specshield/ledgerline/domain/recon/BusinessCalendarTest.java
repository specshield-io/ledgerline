package com.specshield.ledgerline.domain.recon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class BusinessCalendarTest {

    static final BusinessCalendar CAL = ReconFixtures.CALENDAR;

    static LocalDate d(String date) {
        return LocalDate.parse(date);
    }

    @Test
    @DisplayName("weekdays are business days; weekends and the configured holidays are not")
    void businessDays() {
        assertThat(CAL.isBusinessDay(d("2026-12-24"))).as("Thursday").isTrue();
        assertThat(CAL.isBusinessDay(d("2026-12-25"))).as("holiday").isFalse();
        assertThat(CAL.isBusinessDay(d("2026-12-26"))).as("Saturday").isFalse();
        assertThat(CAL.isBusinessDay(d("2026-12-27"))).as("Sunday").isFalse();
        assertThat(CAL.isBusinessDay(d("2026-12-28"))).as("Monday").isTrue();
        assertThat(CAL.isBusinessDay(d("2027-01-01"))).as("holiday").isFalse();
        assertThat(new BusinessCalendar(null).isBusinessDay(d("2026-12-25"))).isTrue();
    }

    @Test
    @DisplayName("next and previous business day skip weekends and holidays and never return the same day")
    void nextAndPrevious() {
        assertThat(CAL.nextBusinessDay(d("2026-12-24"))).isEqualTo(d("2026-12-28"));
        assertThat(CAL.nextBusinessDay(d("2026-12-28"))).isEqualTo(d("2026-12-29"));
        assertThat(CAL.nextBusinessDay(d("2026-12-31"))).isEqualTo(d("2027-01-04"));
        assertThat(CAL.previousBusinessDay(d("2026-12-28"))).isEqualTo(d("2026-12-24"));
        assertThat(CAL.previousBusinessDay(d("2026-12-29"))).isEqualTo(d("2026-12-28"));
    }

    @Test
    @DisplayName("plusBusinessDays moves forward and backward by whole business days")
    void plusBusinessDays() {
        assertThat(CAL.plusBusinessDays(d("2026-12-24"), 0)).isEqualTo(d("2026-12-24"));
        assertThat(CAL.plusBusinessDays(d("2026-12-24"), 1)).isEqualTo(d("2026-12-28"));
        assertThat(CAL.plusBusinessDays(d("2026-12-28"), 2)).isEqualTo(d("2026-12-30"));
        assertThat(CAL.plusBusinessDays(d("2026-12-30"), 2)).isEqualTo(d("2027-01-04"));
        assertThat(CAL.plusBusinessDays(d("2026-12-28"), -1)).isEqualTo(d("2026-12-24"));
        assertThat(CAL.plusBusinessDays(d("2026-12-30"), -3)).isEqualTo(d("2026-12-24"));
        assertThatThrownBy(() -> CAL.plusBusinessDays(null, 1)).isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("businessDaysBetween counts business days after a up to and including b")
    void between() {
        assertThat(CAL.businessDaysBetween(d("2026-12-28"), d("2026-12-28"))).isZero();
        assertThat(CAL.businessDaysBetween(d("2026-12-28"), d("2026-12-30"))).isEqualTo(2);
        assertThat(CAL.businessDaysBetween(d("2026-12-24"), d("2026-12-28"))).isEqualTo(1);
        assertThat(CAL.businessDaysBetween(d("2026-12-24"), d("2026-12-27"))).isZero();
        assertThat(CAL.businessDaysBetween(d("2026-12-30"), d("2026-12-28"))).isEqualTo(-2);
        assertThat(CAL.businessDaysBetween(d("2026-12-24"), d("2027-01-04"))).isEqualTo(5);
    }

    @Test
    @DisplayName("the holidays are copied defensively")
    void copies() {
        Set<LocalDate> holidays = new HashSet<>(Set.of(d("2026-12-24")));
        BusinessCalendar cal = new BusinessCalendar(holidays);
        holidays.clear();
        assertThat(cal.isBusinessDay(d("2026-12-24"))).isFalse();
    }
}
