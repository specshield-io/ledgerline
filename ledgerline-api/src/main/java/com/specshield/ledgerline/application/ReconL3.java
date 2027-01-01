package com.specshield.ledgerline.application;

import com.specshield.ledgerline.domain.ledger.InvariantCode;
import com.specshield.ledgerline.domain.ledger.InvariantResult;
import com.specshield.ledgerline.domain.ledger.InvariantStatus;
import com.specshield.ledgerline.domain.recon.BreakDraft;
import com.specshield.ledgerline.domain.recon.BreakLayer;
import com.specshield.ledgerline.domain.recon.BreakStatus;
import com.specshield.ledgerline.domain.recon.BreakType;
import com.specshield.ledgerline.domain.recon.BusinessCalendar;
import com.specshield.ledgerline.domain.recon.ReconMatcher;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The L3 balance proof (ADR 0007, D8): a failed I7 or I8 is CLEARING_NOT_EXPLAINED, I9 CASH_VARIANCE and I10
 * SUSPENSE_AGED. The break's suggested action names the invariant, so a later pass knows which result clears it.
 */
final class ReconL3 {

    static final Map<InvariantCode, String> ACTIONS = new EnumMap<>(Map.of(
            InvariantCode.PROCESSOR_RECEIVABLE_TIES, "EXPLAIN_PROCESSOR_RECEIVABLE",
            InvariantCode.IN_TRANSIT_TIES, "EXPLAIN_CASH_IN_TRANSIT",
            InvariantCode.CASH_TIES_TO_BANK, "EXPLAIN_CASH_VARIANCE",
            InvariantCode.SUSPENSE_NOT_AGED, "CLEAR_AGED_SUSPENSE"));

    private ReconL3() {}

    static BreakType typeFor(InvariantCode code) {
        return switch (code) {
            case PROCESSOR_RECEIVABLE_TIES, IN_TRANSIT_TIES -> BreakType.CLEARING_NOT_EXPLAINED;
            case CASH_TIES_TO_BANK -> BreakType.CASH_VARIANCE;
            case SUSPENSE_NOT_AGED -> BreakType.SUSPENSE_AGED;
            default -> null;
        };
    }

    /** One OPEN L3 break per failed I7 to I10, with that result's expected and actual figures. */
    static List<BreakDraft> breaksFor(List<InvariantResult> results, long sev1ThresholdMinor) {
        List<BreakDraft> drafts = new ArrayList<>();
        for (InvariantResult r : results) {
            BreakType type = typeFor(r.code());
            if (type == null || r.status() != InvariantStatus.FAIL) {
                continue;
            }
            drafts.add(new BreakDraft(
                    BreakLayer.L3,
                    type,
                    ReconMatcher.severity(type, r.expectedMinor(), r.actualMinor(), Map.of(), sev1ThresholdMinor),
                    BreakStatus.OPEN,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    r.expectedMinor(),
                    r.actualMinor(),
                    Map.of(),
                    null,
                    ACTIONS.get(r.code()),
                    List.of(),
                    List.of()));
        }
        return drafts;
    }

    /** The invariant an L3 break was opened for, from its suggested action. */
    static Optional<InvariantCode> invariantOf(String suggestedAction) {
        return ACTIONS.entrySet().stream()
                .filter(e -> e.getValue().equals(suggestedAction))
                .map(Map.Entry::getKey)
                .findFirst();
    }

    /**
     * The end (23:59:59Z) of the break's due day: {@code slaBusinessDays} business days after the day it opened, or
     * its expected-by date for a type without an SLA of its own (PAYOUT_IN_TRANSIT).
     */
    static Instant slaDueAt(BreakType type, LocalDate expectedBy, LocalDate openedOn, BusinessCalendar calendar) {
        LocalDate due = type.slaBusinessDays() == null
                ? (expectedBy == null ? openedOn : expectedBy)
                : calendar.plusBusinessDays(openedOn, type.slaBusinessDays());
        return endOf(due);
    }

    static Instant endOf(LocalDate day) {
        return day.atTime(LocalTime.of(23, 59, 59)).toInstant(ZoneOffset.UTC);
    }
}
