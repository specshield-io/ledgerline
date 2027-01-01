package com.specshield.ledgerline.domain.recon;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * A MockPay payout derived from its settlement row (ADR 0007, D5 and D6). The reference token ({@code PO-} plus the
 * first 8 characters after {@code po_}, upper case) and the descriptor {@code MOCKPAY} are what the bank line carries.
 */
public record SettlementPayout(
        String payoutId,
        Instant effectiveAt,
        LocalDate expectedArrivalDate,
        long amountMinor,
        PayoutStatus status,
        String traceId,
        String referenceToken,
        String descriptor) {

    public static final String DESCRIPTOR = "MOCKPAY";
    private static final String PREFIX = "po_";
    private static final int TOKEN_LENGTH = 8;

    public SettlementPayout {
        Objects.requireNonNull(payoutId, "payoutId");
        Objects.requireNonNull(effectiveAt, "effectiveAt");
        Objects.requireNonNull(expectedArrivalDate, "expectedArrivalDate");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(referenceToken, "referenceToken");
        Objects.requireNonNull(descriptor, "descriptor");
        if (amountMinor <= 0) {
            throw new IllegalArgumentException("payout " + payoutId + " amount must be positive, was " + amountMinor);
        }
        effectiveAt = effectiveAt.truncatedTo(ChronoUnit.MICROS);
    }

    /**
     * @throws IllegalArgumentException unless the id is {@code po_} followed by at least 8 characters
     */
    public static String referenceToken(String payoutId) {
        if (payoutId == null || !payoutId.startsWith(PREFIX) || payoutId.length() < PREFIX.length() + TOKEN_LENGTH) {
            throw new IllegalArgumentException("payout id must be po_ and at least 8 characters, was " + payoutId);
        }
        return "PO-"
                + payoutId.substring(PREFIX.length(), PREFIX.length() + TOKEN_LENGTH)
                        .toUpperCase(Locale.ROOT);
    }

    /**
     * The date the bank should credit a payout: its effective date if that is a business day and the effective time
     * is before the bank cutoff, otherwise the next business day.
     */
    public static LocalDate expectedArrival(Instant effectiveAt, BusinessCalendar calendar, LocalTime bankCutoffUtc) {
        LocalDate date = LocalDate.ofInstant(effectiveAt, ZoneOffset.UTC);
        LocalTime time = LocalTime.ofInstant(effectiveAt, ZoneOffset.UTC);
        return calendar.isBusinessDay(date) && time.isBefore(bankCutoffUtc) ? date : calendar.nextBusinessDay(date);
    }

    /**
     * One payout per {@code payout} row, for {@code -net} of that row; FAILED when a {@code payout_reversal} row names
     * it in {@code related_payout_id}.
     */
    public static List<SettlementPayout> derive(
            List<SettlementLine> lines, BusinessCalendar calendar, LocalTime bankCutoffUtc) {
        Set<String> failed = lines.stream()
                .filter(l -> l.category() == ReportingCategory.PAYOUT_REVERSAL)
                .map(SettlementLine::relatedPayoutId)
                .collect(Collectors.toSet());
        return lines.stream()
                .filter(l -> l.category() == ReportingCategory.PAYOUT)
                .map(l -> {
                    if (l.payoutId() == null) {
                        throw new IllegalArgumentException("payout row " + l.lineNo() + " has no automatic_payout_id");
                    }
                    Instant effective = l.payoutEffectiveAt() != null ? l.payoutEffectiveAt() : l.createdAt();
                    return new SettlementPayout(
                            l.payoutId(),
                            effective,
                            expectedArrival(effective, calendar, bankCutoffUtc),
                            Math.negateExact(l.netMinor()),
                            failed.contains(l.payoutId()) ? PayoutStatus.FAILED : PayoutStatus.PAID,
                            l.traceId(),
                            referenceToken(l.payoutId()),
                            DESCRIPTOR);
                })
                .toList();
    }
}
