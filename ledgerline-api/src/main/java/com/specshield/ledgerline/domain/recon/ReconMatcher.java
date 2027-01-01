package com.specshield.ledgerline.domain.recon;

import com.specshield.ledgerline.domain.ledger.EntryType;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The three-way matching engine (ADR 0007, D8). Pure and deterministic, with zero amount tolerance. Passes, in order:
 *
 * <ol>
 *   <li>integrity: duplicate balance transactions, and each payout against the lines it nets (R3);
 *   <li>L1 R1: each settlement line against the journal by payment id and entry type, then unmatched journal items;
 *   <li>L2 R2: each PAID payout against bank credits that carry its reference token or trace id;
 *   <li>L2 R4: the payouts still unmatched against MOCKPAY credits of the same amount within the arrival window;
 *   <li>leftover bank lines.
 * </ol>
 *
 * A capture or refund booked at or after the cutoff (D-1 at the processor cutoff) is a CAPTURED_AFTER_CUTOFF
 * reconciling item, whether MockPay lists it as unsettled or not at all.
 *
 * <p>The L3 balance proof (invariants I7 to I10) needs the ledger after the run's postings and lives in the application.
 * Ledger effects are on the clearing accounts only (1000, 1010 and 1100), signed and debit-positive.
 *
 * <p>When several unused journal items fit one settlement line, the earliest is taken; the others stay unmatched.
 */
public final class ReconMatcher {

    public static final String DESCRIPTOR = "MOCKPAY";
    static final Set<String> DEPOSIT_TYPE_CODES = Set.of("165", "142");
    static final String CASH = "1000";
    static final String IN_TRANSIT = "1010";
    static final String RECEIVABLE = "1100";

    private ReconMatcher() {}

    /** Integrity, L1 and L2. */
    public static ReconOutcome match(ReconInput in) {
        Run run = new Run(in);
        run.integrity();
        run.ledgerLayer();
        run.bankLayer();
        return run.outcome();
    }

    /** Only the bank passes (R2, R4 and leftovers), for a later statement of a run whose L1 is done. */
    public static ReconOutcome matchBankLayer(ReconInput in) {
        Run run = new Run(in);
        run.bankLayer();
        return run.outcome();
    }

    /**
     * The type's default severity, or SEV1 when any ledger effect, or the difference between actual and expected, is
     * at least the threshold.
     */
    public static Severity severity(
            BreakType type, Long expected, Long actual, Map<String, Long> effects, long sev1ThresholdMinor) {
        boolean large = effects.values().stream().anyMatch(v -> Math.absExact(v) >= sev1ThresholdMinor)
                || (expected != null
                        && actual != null
                        && Math.absExact(Math.subtractExact(actual, expected)) >= sev1ThresholdMinor);
        return large ? Severity.SEV1 : type.defaultSeverity();
    }

    /** The end of the arrival window: expected arrival plus the window, in business days. */
    public static LocalDate expectedBy(SettlementPayout payout, BusinessCalendar calendar, int windowBusinessDays) {
        return calendar.plusBusinessDays(payout.expectedArrivalDate(), windowBusinessDays);
    }

    private static final class Run {
        private final ReconInput in;
        private final List<MatchResult> matches = new ArrayList<>();
        private final List<BreakDraft> breaks = new ArrayList<>();
        private final List<PostingRequest> postings = new ArrayList<>();
        private final List<ReconcilingItem> items = new ArrayList<>();
        private final List<SettlementPayout> payouts;
        private final List<BankStatementLine> bankLines;
        private final boolean[] consumed;
        private final Set<Integer> ambiguous = new HashSet<>();

        Run(ReconInput in) {
            this.in = in;
            this.payouts = in.payouts().stream()
                    .sorted(Comparator.comparing(SettlementPayout::payoutId))
                    .toList();
            this.bankLines = in.bankLines().stream()
                    .sorted(Comparator.comparingInt(BankStatementLine::lineNo))
                    .toList();
            this.consumed = new boolean[bankLines.size()];
            for (int i = 0; i < bankLines.size(); i++) {
                consumed[i] = in.alreadyConsumedBankLineIds()
                        .contains(bankLines.get(i).id());
            }
        }

        // ---- pass 0: integrity -------------------------------------------------------------------------------

        void integrity() {
            Map<String, SettlementLine> first = new LinkedHashMap<>();
            for (SettlementLine line : in.lines()) {
                SettlementLine earlier = first.putIfAbsent(line.balanceTransactionId(), line);
                if (earlier != null) {
                    breaks.add(lineBreak(
                            BreakType.DUPLICATE_SETTLEMENT_LINE,
                            line,
                            line.payoutId(),
                            null,
                            null,
                            line.netMinor(),
                            Map.of(),
                            "IGNORE_DUPLICATE_CLAIM_PSP",
                            new RuleAttempt(
                                    MatchRule.R1,
                                    "DUPLICATE",
                                    "balance transaction " + line.balanceTransactionId() + " is already on line "
                                            + earlier.lineNo())));
                }
            }
            for (SettlementPayout payout : payouts) {
                long sum = 0;
                int count = 0;
                Long payoutRow = null;
                for (SettlementLine line : in.lines()) {
                    if (payout.payoutId().equals(line.payoutId())) {
                        if (line.category() == ReportingCategory.PAYOUT) {
                            payoutRow = line.id();
                        } else {
                            sum = Math.addExact(sum, line.netMinor());
                            count++;
                        }
                    }
                }
                if (sum == payout.amountMinor()) {
                    matches.add(new MatchResult(
                            BreakLayer.L2,
                            MatchRule.R3,
                            null,
                            null,
                            payout.payoutId(),
                            null,
                            payout.amountMinor(),
                            100,
                            Map.of("lines", count)));
                } else {
                    breaks.add(draft(
                            BreakType.PAYOUT_NETTING_DIFFERENCE,
                            BreakStatus.OPEN,
                            null,
                            null,
                            payout.payoutId(),
                            null,
                            payoutRow,
                            null,
                            payout.amountMinor(),
                            sum,
                            Map.of(),
                            null,
                            null,
                            List.of(),
                            List.of(new RuleAttempt(
                                    MatchRule.R3,
                                    "NETTING_DIFFERS",
                                    "payout " + payout.amountMinor() + ", its " + count + " lines net " + sum))));
                }
            }
        }

        // ---- L1 R1 -------------------------------------------------------------------------------------------

        /** D-1 at the processor cutoff: activity from then on is not yet settled by MockPay (ADR 0007, D5). */
        private Instant cutoff() {
            return in.businessDate()
                    .minusDays(1)
                    .atTime(in.policy().processorCutoffUtc())
                    .toInstant(ZoneOffset.UTC);
        }

        private void afterCutoff(LedgerItem item) {
            items.add(new ReconcilingItem(
                    ReconcilingItem.CAPTURED_AFTER_CUTOFF,
                    item.paymentId() != null ? item.paymentId() : item.entryId().toString(),
                    item.netMinor(),
                    in.calendar().nextBusinessDay(in.businessDate())));
        }

        void ledgerLayer() {
            Instant cutoff = cutoff();
            List<LedgerItem> ledger = in.ledgerItems().stream()
                    .sorted(Comparator.comparing(LedgerItem::effectiveAt).thenComparing(LedgerItem::entryId))
                    .toList();
            boolean[] used = new boolean[ledger.size()];
            Set<String> seen = new HashSet<>();
            for (SettlementLine line : in.lines()) {
                EntryType expectedType = entryTypeFor(line.category());
                if (!seen.add(line.balanceTransactionId()) || expectedType == null) {
                    continue;
                }
                int found = -1;
                for (int i = 0; i < ledger.size() && found < 0; i++) {
                    if (!used[i] && fits(ledger.get(i), expectedType, line)) {
                        found = i;
                    }
                }
                if (found < 0) {
                    notBooked(line, expectedType);
                } else {
                    used[found] = true;
                    compare(line, ledger.get(found));
                }
            }
            for (int i = 0; i < ledger.size(); i++) {
                LedgerItem item = ledger.get(i);
                boolean capturesOrRefunds = item.type() == EntryType.CAPTURE || item.type() == EntryType.REFUND;
                if (used[i] || !capturesOrRefunds) {
                    continue;
                }
                if (item.effectiveAt().isBefore(cutoff)) {
                    breaks.add(draft(
                            BreakType.MISSING_AT_PROCESSOR,
                            BreakStatus.OPEN,
                            item.orderId(),
                            item.paymentId(),
                            item.payoutId(),
                            item.entryId(),
                            null,
                            null,
                            item.netMinor(),
                            null,
                            Map.of(RECEIVABLE, Math.negateExact(item.netMinor())),
                            null,
                            null,
                            List.of(),
                            List.of(new RuleAttempt(
                                    MatchRule.R1,
                                    "NO_CANDIDATE",
                                    "no " + lineCategoryFor(item.type()) + " line for payment_id " + item.paymentId()
                                            + " booked before the " + cutoff + " cutoff"))));
                } else {
                    afterCutoff(item);
                }
            }
        }

        private static EntryType entryTypeFor(ReportingCategory category) {
            return switch (category) {
                case CHARGE -> EntryType.CAPTURE;
                case REFUND -> EntryType.REFUND;
                case DISPUTE -> EntryType.DISPUTE;
                case PAYOUT_REVERSAL -> EntryType.PAYOUT_REVERSAL;
                case FEE, PAYOUT -> null;
            };
        }

        private static String lineCategoryFor(EntryType type) {
            return type == EntryType.CAPTURE ? "charge" : "refund";
        }

        private static boolean fits(LedgerItem item, EntryType expectedType, SettlementLine line) {
            if (item.type() != expectedType) {
                return false;
            }
            return switch (expectedType) {
                case PAYOUT_REVERSAL -> Objects.equals(item.payoutId(), line.relatedPayoutId());
                case REFUND ->
                    Objects.equals(item.paymentId(), line.paymentId())
                            && Math.absExact(item.grossMinor()) == Math.absExact(line.grossMinor());
                default -> Objects.equals(item.paymentId(), line.paymentId());
            };
        }

        private void compare(SettlementLine line, LedgerItem item) {
            if (line.grossMinor() != item.grossMinor()) {
                breaks.add(lineBreak(
                        BreakType.AMOUNT_MISMATCH,
                        line,
                        line.payoutId(),
                        item.entryId(),
                        item.netMinor(),
                        line.netMinor(),
                        Map.of(RECEIVABLE, Math.subtractExact(line.netMinor(), item.netMinor())),
                        null,
                        new RuleAttempt(
                                MatchRule.R1,
                                "GROSS_DIFFERS",
                                "expected " + item.grossMinor() + ", actual " + line.grossMinor())));
            } else if (line.feeMinor() != item.feeMinor()) {
                breaks.add(lineBreak(
                        BreakType.FEE_MISMATCH,
                        line,
                        line.payoutId(),
                        item.entryId(),
                        item.feeMinor(),
                        line.feeMinor(),
                        Map.of(RECEIVABLE, Math.negateExact(Math.subtractExact(line.feeMinor(), item.feeMinor()))),
                        null,
                        new RuleAttempt(
                                MatchRule.R1,
                                "FEE_DIFFERS",
                                "expected " + item.feeMinor() + ", actual " + line.feeMinor())));
            } else {
                Map<String, Object> explanation = new LinkedHashMap<>();
                explanation.put("gross", line.grossMinor());
                explanation.put("fee", line.feeMinor());
                explanation.put("net", line.netMinor());
                if (line.payoutId() == null && !item.effectiveAt().isBefore(cutoff())) {
                    // Matched, but unsettled: it sits in MockPay's ending balance until the next file.
                    afterCutoff(item);
                }
                matches.add(new MatchResult(
                        BreakLayer.L1,
                        MatchRule.R1,
                        item.entryId(),
                        line.id(),
                        line.payoutId(),
                        null,
                        line.netMinor(),
                        100,
                        explanation));
            }
        }

        private void notBooked(SettlementLine line, EntryType expectedType) {
            boolean reversal = expectedType == EntryType.PAYOUT_REVERSAL;
            String detail = "no unmatched " + expectedType + " for "
                    + (reversal ? "payout " + line.relatedPayoutId() : "payment_id " + line.paymentId());
            BreakType type = switch (expectedType) {
                case CAPTURE -> BreakType.MISSING_IN_LEDGER;
                case REFUND -> BreakType.REFUND_NOT_BOOKED;
                case DISPUTE -> BreakType.DISPUTE_NOT_BOOKED;
                default -> BreakType.PAYOUT_REVERSAL_NOT_BOOKED;
            };
            Map<String, Long> effects = reversal
                    ? Map.of(RECEIVABLE, line.grossMinor(), IN_TRANSIT, Math.negateExact(line.grossMinor()))
                    : Map.of(RECEIVABLE, line.netMinor());
            breaks.add(lineBreak(
                    type,
                    line,
                    reversal ? line.relatedPayoutId() : line.payoutId(),
                    null,
                    null,
                    line.netMinor(),
                    effects,
                    null,
                    new RuleAttempt(MatchRule.R1, "NO_CANDIDATE", detail)));
        }

        private BreakDraft lineBreak(
                BreakType type,
                SettlementLine line,
                String payoutId,
                UUID entryId,
                Long expected,
                Long actual,
                Map<String, Long> effects,
                String action,
                RuleAttempt attempt) {
            return draft(
                    type,
                    BreakStatus.OPEN,
                    line.orderId(),
                    line.paymentId(),
                    payoutId,
                    entryId,
                    line.id(),
                    null,
                    expected,
                    actual,
                    effects,
                    null,
                    action,
                    List.of(),
                    List.of(attempt));
        }

        // ---- L2 R2 and R4, leftovers -------------------------------------------------------------------------

        void bankLayer() {
            if (in.statementAsOf() == null) {
                return;
            }
            List<SettlementPayout> byAmount = new ArrayList<>();
            Map<String, RuleAttempt> referenceAttempts = new LinkedHashMap<>();
            for (SettlementPayout payout : payouts) {
                if (payout.status() != PayoutStatus.PAID
                        || in.alreadyMatchedPayoutIds().contains(payout.payoutId())) {
                    continue;
                }
                List<Integer> referencing = new ArrayList<>();
                List<Integer> exact = new ArrayList<>();
                for (int i = 0; i < bankLines.size(); i++) {
                    BankStatementLine line = bankLines.get(i);
                    if (available(i) && DEPOSIT_TYPE_CODES.contains(line.typeCode()) && references(payout, line)) {
                        referencing.add(i);
                        if (line.amountMinor() == payout.amountMinor()) {
                            exact.add(i);
                        }
                    }
                }
                if (exact.size() == 1) {
                    deposit(payout, exact.getFirst(), MatchRule.R2, 100, Map.of("reference", payout.referenceToken()));
                } else if (referencing.size() == 1) {
                    BankStatementLine line = bankLines.get(referencing.getFirst());
                    consumed[referencing.getFirst()] = true;
                    breaks.add(draft(
                            BreakType.PAYOUT_AMOUNT_MISMATCH,
                            BreakStatus.OPEN,
                            null,
                            null,
                            payout.payoutId(),
                            null,
                            null,
                            line.id(),
                            payout.amountMinor(),
                            line.amountMinor(),
                            Map.of(CASH, line.amountMinor()),
                            null,
                            null,
                            List.of(),
                            List.of(new RuleAttempt(
                                    MatchRule.R2,
                                    "AMOUNT_DIFFERS",
                                    "payout " + payout.amountMinor() + ", bank line " + line.lineNo() + " "
                                            + line.amountMinor()))));
                } else {
                    byAmount.add(payout);
                    referenceAttempts.put(
                            payout.payoutId(),
                            new RuleAttempt(
                                    MatchRule.R2,
                                    referencing.isEmpty() ? "NO_REFERENCE" : "SEVERAL_REFERENCES",
                                    referencing.isEmpty()
                                            ? "no bank credit names " + payout.referenceToken() + " or its trace id"
                                            : referencing.size() + " bank credits name " + payout.referenceToken()));
                }
            }
            for (SettlementPayout payout : byAmount) {
                byAmountAndWindow(payout, referenceAttempts.get(payout.payoutId()));
            }
            leftovers();
        }

        private void byAmountAndWindow(SettlementPayout payout, RuleAttempt referenceAttempt) {
            LocalDate expected = payout.expectedArrivalDate();
            LocalDate end = expectedBy(payout, in.calendar(), in.policy().arrivalWindowBusinessDays());
            List<Integer> found = new ArrayList<>();
            for (int i = 0; i < bankLines.size(); i++) {
                BankStatementLine line = bankLines.get(i);
                if (available(i)
                        && line.direction() == Direction.CREDIT
                        && line.amountMinor() == payout.amountMinor()
                        && !line.valueDate().isBefore(expected)
                        && !line.valueDate().isAfter(end)
                        && line.fullText().contains(DESCRIPTOR)) {
                    found.add(i);
                }
            }
            if (found.size() == 1) {
                int i = found.getFirst();
                deposit(
                        payout,
                        i,
                        MatchRule.R4,
                        score(payout, bankLines.get(i)),
                        Map.of("businessDaysLate", late(payout, bankLines.get(i)), "reference", false));
                return;
            }
            if (found.size() > 1) {
                ambiguous.addAll(found);
                List<MatchCandidate> candidates = found.stream()
                        .map(bankLines::get)
                        .sorted(Comparator.comparingInt((BankStatementLine l) -> score(payout, l))
                                .reversed()
                                .thenComparing(BankStatementLine::id, Comparator.nullsLast(Comparator.naturalOrder()))
                                .thenComparingInt(BankStatementLine::lineNo))
                        .map(l -> candidate(payout, l))
                        .toList();
                breaks.add(draft(
                        BreakType.AMBIGUOUS_MATCH,
                        BreakStatus.OPEN,
                        null,
                        null,
                        payout.payoutId(),
                        null,
                        null,
                        null,
                        payout.amountMinor(),
                        null,
                        Map.of(CASH, payout.amountMinor()),
                        end,
                        "PICK_CANDIDATE",
                        candidates,
                        List.of(
                                referenceAttempt,
                                new RuleAttempt(
                                        MatchRule.R4,
                                        "AMBIGUOUS",
                                        found.size() + " MOCKPAY credits of " + payout.amountMinor() + " between "
                                                + expected + " and " + end))));
                return;
            }
            boolean inTransit = !in.statementAsOf().isAfter(end);
            List<RuleAttempt> attempts = List.of(
                    referenceAttempt,
                    new RuleAttempt(
                            MatchRule.R4,
                            "NO_CANDIDATE",
                            "no MOCKPAY credit of " + payout.amountMinor() + " between " + expected + " and " + end));
            breaks.add(draft(
                    inTransit ? BreakType.PAYOUT_IN_TRANSIT : BreakType.PAYOUT_OVERDUE,
                    inTransit ? BreakStatus.IN_TRANSIT : BreakStatus.OPEN,
                    null,
                    null,
                    payout.payoutId(),
                    null,
                    null,
                    null,
                    payout.amountMinor(),
                    null,
                    Map.of(),
                    end,
                    null,
                    List.of(),
                    attempts));
            if (inTransit) {
                items.add(
                        new ReconcilingItem(ReconcilingItem.IN_TRANSIT, payout.payoutId(), payout.amountMinor(), end));
            }
        }

        /** 100 - 10 per business day late - 20 without the payout's reference, never below 0. */
        private int score(SettlementPayout payout, BankStatementLine line) {
            return Math.max(0, 100 - 10 * late(payout, line) - (references(payout, line) ? 0 : 20));
        }

        private MatchCandidate candidate(SettlementPayout payout, BankStatementLine line) {
            int late = late(payout, line);
            boolean referenced = references(payout, line);
            List<String> reasons = new ArrayList<>();
            reasons.add("amount equals payout " + payout.payoutId());
            reasons.add(late == 0 ? "value date on the expected day" : "value date " + late + " business days late");
            reasons.add("text contains " + DESCRIPTOR);
            reasons.add(referenced ? "names " + payout.referenceToken() : "no payout reference");
            return new MatchCandidate(
                    String.valueOf(line.id()), line.amountMinor(), line.valueDate(), score(payout, line), reasons);
        }

        private int late(SettlementPayout payout, BankStatementLine line) {
            return in.calendar().businessDaysBetween(payout.expectedArrivalDate(), line.valueDate());
        }

        private void deposit(SettlementPayout payout, int index, MatchRule rule, int score, Map<String, Object> why) {
            BankStatementLine line = bankLines.get(index);
            consumed[index] = true;
            matches.add(new MatchResult(
                    BreakLayer.L2, rule, null, null, payout.payoutId(), line.id(), payout.amountMinor(), score, why));
            postings.add(new PostingRequest(
                    EntryType.BANK_DEPOSIT, payout.payoutId(), line.id(), line.amountMinor(), line.valueDate()));
        }

        private void leftovers() {
            for (int i = 0; i < bankLines.size(); i++) {
                BankStatementLine line = bankLines.get(i);
                if (!available(i) || ambiguous.contains(i)) {
                    continue;
                }
                if (line.direction() == Direction.CREDIT) {
                    breaks.add(bankBreak(
                            BreakType.UNEXPECTED_BANK_CREDIT,
                            line,
                            Map.of(),
                            null,
                            List.of(
                                    new RuleAttempt(
                                            MatchRule.R2, "NO_PAYOUT", "names no PAID payout's reference or trace id"),
                                    new RuleAttempt(
                                            MatchRule.R4,
                                            "NO_PAYOUT",
                                            "no unmatched payout of " + line.amountMinor() + " is due"))));
                    postings.add(new PostingRequest(
                            EntryType.UNIDENTIFIED_RECEIPT, null, line.id(), line.amountMinor(), line.valueDate()));
                } else {
                    breaks.add(bankBreak(
                            BreakType.UNEXPECTED_BANK_DEBIT,
                            line,
                            Map.of(CASH, Math.negateExact(line.amountMinor())),
                            "698".equals(line.typeCode()) ? "BOOK_BANK_FEE" : "INVESTIGATE",
                            List.of(new RuleAttempt(
                                    MatchRule.R2,
                                    "DEBIT",
                                    "type " + line.typeCode() + " is a debit, never a payout"))));
                }
            }
        }

        private BreakDraft bankBreak(
                BreakType type,
                BankStatementLine line,
                Map<String, Long> effects,
                String action,
                List<RuleAttempt> attempts) {
            return draft(
                    type,
                    BreakStatus.OPEN,
                    null,
                    null,
                    null,
                    null,
                    null,
                    line.id(),
                    null,
                    line.amountMinor(),
                    effects,
                    null,
                    action,
                    List.of(),
                    attempts);
        }

        private boolean available(int index) {
            return !consumed[index];
        }

        private static boolean references(SettlementPayout payout, BankStatementLine line) {
            String text = line.fullText();
            return payout.referenceToken().equals(line.customerRef())
                    || text.contains(payout.referenceToken())
                    || (payout.traceId() != null && text.contains(payout.traceId()));
        }

        // ---- building and ordering ----------------------------------------------------------------------------

        private BreakDraft draft(
                BreakType type,
                BreakStatus status,
                UUID orderId,
                String paymentId,
                String payoutId,
                UUID entryId,
                Long settlementLineId,
                Long bankLineId,
                Long expected,
                Long actual,
                Map<String, Long> effects,
                LocalDate expectedBy,
                String action,
                List<MatchCandidate> candidates,
                List<RuleAttempt> attempts) {
            return new BreakDraft(
                    type.layer(),
                    type,
                    severity(type, expected, actual, effects, in.policy().sev1ThresholdMinor()),
                    status,
                    orderId,
                    paymentId,
                    payoutId,
                    entryId,
                    settlementLineId,
                    bankLineId,
                    expected,
                    actual,
                    effects,
                    expectedBy,
                    action,
                    candidates,
                    attempts);
        }

        ReconOutcome outcome() {
            List<MatchResult> sortedMatches = matches.stream()
                    .sorted(Comparator.comparing(MatchResult::layer)
                            .thenComparing(MatchResult::rule)
                            .thenComparing(m ->
                                    key(m.payoutId(), null, m.settlementLineId(), m.bankLineId(), m.journalEntryId())))
                    .toList();
            List<BreakDraft> sortedBreaks = breaks.stream()
                    .sorted(Comparator.comparing(BreakDraft::layer)
                            .thenComparing(BreakDraft::type)
                            .thenComparing(b -> key(
                                    b.payoutId(),
                                    b.paymentId(),
                                    b.settlementLineId(),
                                    b.bankLineId(),
                                    b.journalEntryId())))
                    .toList();
            List<PostingRequest> sortedPostings = postings.stream()
                    .sorted(Comparator.comparing(PostingRequest::type)
                            .thenComparing(p -> key(p.payoutId(), null, null, p.bankLineId(), null)))
                    .toList();
            List<ReconcilingItem> sortedItems = items.stream()
                    .sorted(Comparator.comparing(ReconcilingItem::kind).thenComparing(ReconcilingItem::ref))
                    .toList();
            return new ReconOutcome(sortedMatches, sortedBreaks, sortedPostings, sortedItems);
        }

        /** A sortable reference: the ids that name the record, numbers zero-padded so they sort numerically. */
        private static String key(String payoutId, String paymentId, Long lineId, Long bankLineId, UUID entryId) {
            return String.join(
                    "|",
                    payoutId == null ? "" : payoutId,
                    paymentId == null ? "" : paymentId,
                    lineId == null ? "" : String.format("%019d", lineId),
                    bankLineId == null ? "" : String.format("%019d", bankLineId),
                    entryId == null ? "" : entryId.toString());
        }
    }
}
