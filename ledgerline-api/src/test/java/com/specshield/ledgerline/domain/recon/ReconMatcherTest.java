package com.specshield.ledgerline.domain.recon;

import static com.specshield.ledgerline.domain.recon.MatcherData.DAY;
import static com.specshield.ledgerline.domain.recon.MatcherData.PAYOUT;
import static com.specshield.ledgerline.domain.recon.MatcherData.PAYOUT_AT;
import static com.specshield.ledgerline.domain.recon.MatcherData.TOKEN;
import static com.specshield.ledgerline.domain.recon.MatcherData.TRACE;
import static com.specshield.ledgerline.domain.recon.MatcherData.entry;
import static com.specshield.ledgerline.domain.recon.MatcherData.payment;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.specshield.ledgerline.domain.ledger.EntryType;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class ReconMatcherTest {

    private static BreakDraft only(ReconOutcome out, BreakType type) {
        List<BreakDraft> found =
                out.breaks().stream().filter(b -> b.type() == type).toList();
        assertThat(found).as("breaks of type " + type).hasSize(1);
        return found.getFirst();
    }

    private static List<MatchRule> rules(ReconOutcome out) {
        return out.matches().stream().map(MatchResult::rule).toList();
    }

    @Test
    @DisplayName("the clean example matches every line (R1), nets its payout (R3) and finds the deposit (R2)")
    void clean() {
        ReconOutcome out = MatcherData.clean().match();

        assertThat(out.breaks()).isEmpty();
        assertThat(rules(out))
                .containsExactly(MatchRule.R1, MatchRule.R1, MatchRule.R1, MatchRule.R1, MatchRule.R2, MatchRule.R3);
        MatchResult r1 = out.matches().getFirst();
        assertThat(r1.layer()).isEqualTo(BreakLayer.L1);
        assertThat(r1.score()).isEqualTo(100);
        assertThat(r1.journalEntryId()).isEqualTo(entry(1));
        assertThat(r1.settlementLineId()).isEqualTo(1L);
        assertThat(r1.payoutId()).isEqualTo(PAYOUT);
        assertThat(r1.amountMinor()).isEqualTo(4824);
        assertThat(r1.explanation()).isEqualTo(Map.of("gross", 4999L, "fee", 175L, "net", 4824L));
        MatchResult r2 = out.matches().get(4);
        assertThat(r2.layer()).isEqualTo(BreakLayer.L2);
        assertThat(r2.bankLineId()).isEqualTo(101L);
        assertThat(r2.amountMinor()).isEqualTo(16843);
        assertThat(r2.score()).isEqualTo(100);
        assertThat(r2.explanation()).isEqualTo(Map.of("reference", TOKEN));
        MatchResult r3 = out.matches().getLast();
        assertThat(r3.payoutId()).isEqualTo(PAYOUT);
        assertThat(r3.explanation()).isEqualTo(Map.of("lines", 4));
        assertThat(out.postings())
                .containsExactly(new PostingRequest(EntryType.BANK_DEPOSIT, PAYOUT, 101L, 16843, DAY));
        assertThat(out.reconcilingItems()).isEmpty();
    }

    @Nested
    class Integrity {

        @Test
        @DisplayName("DUPLICATE_SETTLEMENT_LINE: the repeat is a break with no effect; the payout no longer nets")
        void duplicate() {
            MatcherData d = MatcherData.clean();
            SettlementLine repeat = d.line(
                    "txn_7f3a9c210000000000000002",
                    ReportingCategory.CHARGE,
                    payment(2),
                    PAYOUT,
                    null,
                    2500,
                    103,
                    "2026-12-23T16:40:00Z");
            d.lines.add(repeat);

            ReconOutcome out = d.match();

            BreakDraft dup = only(out, BreakType.DUPLICATE_SETTLEMENT_LINE);
            assertThat(dup.layer()).isEqualTo(BreakLayer.L1);
            assertThat(dup.settlementLineId()).isEqualTo(repeat.id());
            assertThat(dup.paymentId()).isEqualTo(payment(2));
            assertThat(dup.expectedMinor()).isNull();
            assertThat(dup.actualMinor()).isEqualTo(2397);
            assertThat(dup.ledgerEffects()).isEmpty();
            assertThat(dup.severity()).isEqualTo(Severity.SEV3);
            assertThat(dup.suggestedAction()).isEqualTo("IGNORE_DUPLICATE_CLAIM_PSP");
            assertThat(dup.rulesTried())
                    .containsExactly(new RuleAttempt(
                            MatchRule.R1,
                            "DUPLICATE",
                            "balance transaction txn_7f3a9c210000000000000002 is already on line 2"));
            // The first copy still matches; the repeat is never matched.
            assertThat(rules(out)).filteredOn(r -> r == MatchRule.R1).hasSize(4);

            BreakDraft netting = only(out, BreakType.PAYOUT_NETTING_DIFFERENCE);
            assertThat(netting.payoutId()).isEqualTo(PAYOUT);
            assertThat(netting.expectedMinor()).isEqualTo(16843);
            assertThat(netting.actualMinor()).isEqualTo(16843 + 2397);
            assertThat(netting.ledgerEffects()).isEmpty();
            assertThat(netting.severity()).isEqualTo(Severity.SEV2);
            assertThat(netting.settlementLineId()).isEqualTo(5L);
            assertThat(netting.rulesTried())
                    .containsExactly(
                            new RuleAttempt(MatchRule.R3, "NETTING_DIFFERS", "payout 16843, its 5 lines net 19240"));
            assertThat(rules(out)).doesNotContain(MatchRule.R3);
        }

        @Test
        @DisplayName("PAYOUT_NETTING_DIFFERENCE: a payout that is not the net of its lines")
        void netting() {
            MatcherData d = new MatcherData();
            d.charge(1, "2026-12-23T14:05:00Z", 4999, 175);
            d.payout(PAYOUT, PAYOUT_AT, TRACE, 4900, PayoutStatus.PAID);
            d.credit("165", 4900, DAY, TOKEN, "MOCKPAY TRANSFER " + TOKEN);

            BreakDraft b = only(d.match(), BreakType.PAYOUT_NETTING_DIFFERENCE);

            assertThat(b.expectedMinor()).isEqualTo(4900);
            assertThat(b.actualMinor()).isEqualTo(4824);
            assertThat(b.amountMinor()).isEqualTo(76);
            assertThat(b.layer()).isEqualTo(BreakLayer.L2);
        }
    }

    @Nested
    class LedgerLayer {

        @Test
        @DisplayName("AMOUNT_MISMATCH: gross differs; the effect on 1100 is the line's net minus the ledger's net")
        void amountMismatch() {
            MatcherData d = MatcherData.clean();
            d.ledger.set(0, MatcherData.capture(1, payment(1), "2026-12-23T14:05:00Z", 5099, 175));

            BreakDraft b = only(d.match(), BreakType.AMOUNT_MISMATCH);

            assertThat(b.journalEntryId()).isEqualTo(entry(1));
            assertThat(b.settlementLineId()).isEqualTo(1L);
            assertThat(b.expectedMinor()).isEqualTo(4924);
            assertThat(b.actualMinor()).isEqualTo(4824);
            assertThat(b.ledgerEffects()).isEqualTo(Map.of("1100", -100L));
            assertThat(b.severity()).isEqualTo(Severity.SEV2);
            assertThat(b.rulesTried())
                    .containsExactly(new RuleAttempt(MatchRule.R1, "GROSS_DIFFERS", "expected 5099, actual 4999"));
        }

        @Test
        @DisplayName("FEE_MISMATCH: same gross, MockPay took 11 cents more; 1100 must come down by 11")
        void feeMismatch() {
            MatcherData d = new MatcherData();
            d.ledger.add(MatcherData.capture(1, payment(1), "2026-12-23T14:05:00Z", 4999, 175));
            d.lines.add(d.line(1, ReportingCategory.CHARGE, payment(1), PAYOUT, 4999, 186, "2026-12-23T14:05:00Z"));
            d.payout(PAYOUT, PAYOUT_AT, TRACE);
            d.credit("165", 4813, DAY, TOKEN, "MOCKPAY TRANSFER " + TOKEN);

            ReconOutcome out = d.match();

            BreakDraft b = only(out, BreakType.FEE_MISMATCH);
            assertThat(b.expectedMinor()).isEqualTo(175);
            assertThat(b.actualMinor()).isEqualTo(186);
            assertThat(b.ledgerEffects()).isEqualTo(Map.of("1100", -11L));
            assertThat(b.severity()).isEqualTo(Severity.SEV3);
            assertThat(b.rulesTried())
                    .containsExactly(new RuleAttempt(MatchRule.R1, "FEE_DIFFERS", "expected 175, actual 186"));
            assertThat(out.breaks()).hasSize(1);
        }

        @Test
        @DisplayName("MISSING_IN_LEDGER: a charge MockPay settled that the journal never captured")
        void missingInLedger() {
            MatcherData d = MatcherData.clean();
            d.ledger.remove(1);

            BreakDraft b = only(d.match(), BreakType.MISSING_IN_LEDGER);

            assertThat(b.paymentId()).isEqualTo(payment(2));
            assertThat(b.expectedMinor()).isNull();
            assertThat(b.actualMinor()).isEqualTo(2397);
            assertThat(b.ledgerEffects()).isEqualTo(Map.of("1100", 2397L));
            assertThat(b.severity()).isEqualTo(Severity.SEV2);
            assertThat(b.rulesTried())
                    .containsExactly(new RuleAttempt(
                            MatchRule.R1, "NO_CANDIDATE", "no unmatched CAPTURE for payment_id " + payment(2)));
        }

        @Test
        @DisplayName("REFUND_NOT_BOOKED: a refund MockPay paid that the journal never booked")
        void refundNotBooked() {
            MatcherData d = MatcherData.clean();
            d.ledger.remove(3);

            BreakDraft b = only(d.match(), BreakType.REFUND_NOT_BOOKED);

            assertThat(b.actualMinor()).isEqualTo(-2000);
            assertThat(b.ledgerEffects()).isEqualTo(Map.of("1100", -2000L));
            assertThat(b.severity()).isEqualTo(Severity.SEV2);
            assertThat(b.rulesTried().getFirst().result()).isEqualTo("NO_CANDIDATE");
        }

        @Test
        @DisplayName("a refund of another amount is REFUND_NOT_BOOKED, and the journal's refund MISSING_AT_PROCESSOR")
        void refundOfAnotherAmount() {
            MatcherData d = MatcherData.clean();
            d.ledger.set(
                    3,
                    new LedgerItem(
                            entry(4),
                            EntryType.REFUND,
                            payment(1),
                            null,
                            null,
                            -1500,
                            0,
                            -1500,
                            Instant.parse("2026-12-23T21:30:00Z")));

            ReconOutcome out = d.match();

            assertThat(only(out, BreakType.REFUND_NOT_BOOKED).ledgerEffects()).isEqualTo(Map.of("1100", -2000L));
            BreakDraft missing = only(out, BreakType.MISSING_AT_PROCESSOR);
            assertThat(missing.journalEntryId()).isEqualTo(entry(4));
            assertThat(missing.ledgerEffects()).isEqualTo(Map.of("1100", 1500L));
        }

        @Test
        @DisplayName("DISPUTE_NOT_BOOKED, and a booked dispute matches on gross and fee")
        void dispute() {
            MatcherData d = MatcherData.clean();
            d.lines.add(d.line(6, ReportingCategory.DISPUTE, payment(3), null, -12000, 1500, "2026-12-23T20:00:00Z"));

            BreakDraft b = only(d.match(), BreakType.DISPUTE_NOT_BOOKED);
            assertThat(b.actualMinor()).isEqualTo(-13500);
            assertThat(b.ledgerEffects()).isEqualTo(Map.of("1100", -13500L));
            assertThat(b.severity()).isEqualTo(Severity.SEV2);
            assertThat(b.payoutId()).isNull();

            d.ledger.add(new LedgerItem(
                    entry(6),
                    EntryType.DISPUTE,
                    payment(3),
                    null,
                    null,
                    -12000,
                    1500,
                    -13500,
                    Instant.parse("2026-12-23T20:00:00Z")));
            ReconOutcome booked = d.match();
            assertThat(booked.breaks()).isEmpty();
            assertThat(booked.matches())
                    .anySatisfy(m -> assertThat(m.journalEntryId()).isEqualTo(entry(6)));
        }

        @Test
        @DisplayName("PAYOUT_REVERSAL_NOT_BOOKED moves 1100 up and 1010 down; the FAILED payout is skipped at L2")
        void payoutReversal() {
            MatcherData d = new MatcherData();
            d.charge(1, "2026-12-23T14:05:00Z", 4999, 175);
            d.payout(PAYOUT, PAYOUT_AT, TRACE, 4824, PayoutStatus.FAILED);
            d.lines.add(d.line(
                    "txn_7f3a9c210000000000000009",
                    ReportingCategory.PAYOUT_REVERSAL,
                    null,
                    null,
                    PAYOUT,
                    4824,
                    0,
                    "2026-12-24T09:00:00Z"));

            ReconOutcome out = d.match();

            BreakDraft b = only(out, BreakType.PAYOUT_REVERSAL_NOT_BOOKED);
            assertThat(b.payoutId()).isEqualTo(PAYOUT);
            assertThat(b.actualMinor()).isEqualTo(4824);
            assertThat(b.ledgerEffects()).isEqualTo(Map.of("1100", 4824L, "1010", -4824L));
            assertThat(b.severity()).isEqualTo(Severity.SEV1);
            assertThat(b.rulesTried())
                    .containsExactly(new RuleAttempt(
                            MatchRule.R1, "NO_CANDIDATE", "no unmatched PAYOUT_REVERSAL for payout " + PAYOUT));
            assertThat(out.breaks()).hasSize(1);

            d.ledger.add(new LedgerItem(
                    entry(9),
                    EntryType.PAYOUT_REVERSAL,
                    null,
                    PAYOUT,
                    null,
                    4824,
                    0,
                    4824,
                    Instant.parse("2026-12-24T09:00:00Z")));
            assertThat(d.match().breaks()).isEmpty();
        }

        @Test
        @DisplayName("MISSING_AT_PROCESSOR before the D-1 22:00Z cutoff; at or after it, a reconciling item")
        void missingAtProcessor() {
            MatcherData d = MatcherData.clean();
            d.ledger.add(MatcherData.capture(7, "mp_extra_before", "2026-12-23T21:59:59Z", 1000, 59));
            d.ledger.add(MatcherData.capture(8, "mp_extra_at", "2026-12-23T22:00:00Z", 2000, 88));

            ReconOutcome out = d.match();

            BreakDraft b = only(out, BreakType.MISSING_AT_PROCESSOR);
            assertThat(b.paymentId()).isEqualTo("mp_extra_before");
            assertThat(b.journalEntryId()).isEqualTo(entry(7));
            assertThat(b.expectedMinor()).isEqualTo(941);
            assertThat(b.actualMinor()).isNull();
            assertThat(b.ledgerEffects()).isEqualTo(Map.of("1100", -941L));
            assertThat(b.severity()).isEqualTo(Severity.SEV2);
            assertThat(b.rulesTried().getFirst().result()).isEqualTo("NO_CANDIDATE");
            assertThat(out.reconcilingItems())
                    .containsExactly(new ReconcilingItem(
                            "CAPTURED_AFTER_CUTOFF", "mp_extra_at", 1912, LocalDate.parse("2026-12-28")));
        }

        @Test
        @DisplayName("of two journal captures for one payment the earliest matches; the other is MISSING_AT_PROCESSOR")
        void earliestCandidateWins() {
            MatcherData d = MatcherData.clean();
            d.ledger.add(MatcherData.capture(20, payment(1), "2026-12-23T15:00:00Z", 4999, 175));
            d.ledger.add(new LedgerItem(
                    entry(21),
                    EntryType.REFUND,
                    "mp_lost",
                    null,
                    null,
                    -300,
                    0,
                    -300,
                    Instant.parse("2026-12-23T12:00:00Z")));

            ReconOutcome out = d.match();

            assertThat(out.matches())
                    .anySatisfy(m -> assertThat(m.journalEntryId()).isEqualTo(entry(1)));
            List<BreakDraft> missing = out.breaks().stream()
                    .filter(b -> b.type() == BreakType.MISSING_AT_PROCESSOR)
                    .toList();
            assertThat(missing).extracting(BreakDraft::journalEntryId).containsExactlyInAnyOrder(entry(20), entry(21));
            assertThat(missing)
                    .extracting(b -> b.rulesTried().getFirst().detail())
                    .containsExactlyInAnyOrder(
                            "no charge line for payment_id " + payment(1)
                                    + " booked before the 2026-12-23T22:00:00Z cutoff",
                            "no refund line for payment_id mp_lost booked before the 2026-12-23T22:00:00Z cutoff");
        }

        @Test
        @DisplayName("a capture after the cutoff that MockPay lists as unsettled matches and is a reconciling item")
        void unsettledAfterCutoff() {
            MatcherData d = MatcherData.clean();
            d.ledger.add(MatcherData.capture(39, payment(9), "2026-12-23T22:15:00Z", 1000, 59));
            d.lines.add(d.line(9, ReportingCategory.CHARGE, payment(9), null, 1000, 59, "2026-12-23T22:15:00Z"));
            d.ledger.add(MatcherData.capture(38, payment(8), "2026-12-23T21:00:00Z", 2000, 88));
            d.lines.add(d.line(8, ReportingCategory.CHARGE, payment(8), null, 2000, 88, "2026-12-23T21:00:00Z"));

            ReconOutcome out = d.match();

            assertThat(out.breaks()).isEmpty();
            assertThat(out.matches())
                    .anySatisfy(m -> assertThat(m.journalEntryId()).isEqualTo(entry(39)));
            assertThat(out.reconcilingItems())
                    .containsExactly(new ReconcilingItem(
                            "CAPTURED_AFTER_CUTOFF", payment(9), 941, LocalDate.parse("2026-12-28")));
        }

        @Test
        @DisplayName("unmatched disputes and payout reversals in the journal are not MISSING_AT_PROCESSOR")
        void onlyCapturesAndRefundsAreMissingAtProcessor() {
            MatcherData d = MatcherData.clean();
            d.ledger.add(new LedgerItem(
                    entry(30),
                    EntryType.DISPUTE,
                    "mp_x",
                    null,
                    null,
                    -100,
                    0,
                    -100,
                    Instant.parse("2026-12-01T00:00:00Z")));

            assertThat(d.match().breaks()).isEmpty();
        }

        @Test
        @DisplayName("fee rows have no ledger rule and are left to the balance proof")
        void feeRowsIgnored() {
            MatcherData d = MatcherData.clean();
            d.lines.add(d.line(9, ReportingCategory.FEE, null, null, -500, 0, "2026-12-23T12:00:00Z"));

            assertThat(d.match().breaks()).isEmpty();
        }
    }

    @Nested
    class BankLayer {

        @Test
        @DisplayName("R2 also matches on the trace id in the text")
        void traceId() {
            MatcherData d = MatcherData.clean();
            d.bank.clear();
            d.credit("142", 16843, DAY, null, "ACH CREDIT TRACE " + TRACE);

            ReconOutcome out = d.match();

            assertThat(out.breaks()).isEmpty();
            assertThat(rules(out)).contains(MatchRule.R2);
        }

        @Test
        @DisplayName("PAYOUT_AMOUNT_MISMATCH: the referenced credit is consumed and explains the bank's cash")
        void payoutAmountMismatch() {
            MatcherData d = MatcherData.clean();
            d.bank.clear();
            BankStatementLine line = d.credit("165", 16800, DAY, TOKEN, "MOCKPAY TRANSFER " + TOKEN);

            ReconOutcome out = d.match();

            BreakDraft b = only(out, BreakType.PAYOUT_AMOUNT_MISMATCH);
            assertThat(b.payoutId()).isEqualTo(PAYOUT);
            assertThat(b.bankLineId()).isEqualTo(line.id());
            assertThat(b.expectedMinor()).isEqualTo(16843);
            assertThat(b.actualMinor()).isEqualTo(16800);
            assertThat(b.ledgerEffects()).isEqualTo(Map.of("1000", 16800L));
            assertThat(b.severity()).isEqualTo(Severity.SEV2);
            assertThat(b.rulesTried())
                    .containsExactly(
                            new RuleAttempt(MatchRule.R2, "AMOUNT_DIFFERS", "payout 16843, bank line 1 16800"));
            assertThat(out.breaks()).hasSize(1);
            assertThat(out.postings()).isEmpty();
        }

        @Test
        @DisplayName("R4: one unreferenced MOCKPAY credit of the amount, a business day late, scores 70")
        void amountAndWindow() {
            MatcherData d = MatcherData.clean();
            d.bank.clear();
            d.credit("165", 16843, LocalDate.parse("2026-12-28"), null, "MOCKPAY TRANSFER");

            ReconOutcome out = d.match();

            assertThat(out.breaks()).isEmpty();
            MatchResult r4 = out.matches().stream()
                    .filter(m -> m.rule() == MatchRule.R4)
                    .findFirst()
                    .orElseThrow();
            assertThat(r4.score()).isEqualTo(70);
            assertThat(r4.explanation()).isEqualTo(Map.of("businessDaysLate", 1, "reference", false));
            assertThat(out.postings())
                    .containsExactly(new PostingRequest(
                            EntryType.BANK_DEPOSIT, PAYOUT, 101L, 16843, LocalDate.parse("2026-12-28")));
        }

        @Test
        @DisplayName("R4 ignores credits outside the window, of another amount, or without MOCKPAY")
        void amountAndWindowBounds() {
            MatcherData d = MatcherData.clean();
            d.bank.clear();
            d.credit("165", 16843, LocalDate.parse("2026-12-23"), null, "MOCKPAY EARLY");
            d.credit("165", 16843, LocalDate.parse("2026-12-30"), null, "MOCKPAY LATE");
            d.credit("165", 16844, DAY, null, "MOCKPAY OTHER AMOUNT");
            d.credit("165", 16843, DAY, null, "SOMEONE ELSE");
            d.credit("195", 16843, LocalDate.parse("2026-12-29"), TOKEN, "MOCKPAY LAST DAY");

            ReconOutcome out = d.match();

            MatchResult r4 = out.matches().stream()
                    .filter(m -> m.rule() == MatchRule.R4)
                    .findFirst()
                    .orElseThrow();
            // Type 195 is not a deposit type for R2, but R4 takes it on the last day of the window, with its reference.
            assertThat(r4.bankLineId()).isEqualTo(105L);
            assertThat(r4.score()).isEqualTo(80);
            assertThat(out.breaks())
                    .extracting(BreakDraft::type)
                    .containsOnly(BreakType.UNEXPECTED_BANK_CREDIT)
                    .hasSize(4);
        }

        @Test
        @DisplayName("AMBIGUOUS_MATCH lists every candidate by score, then bank line; none is consumed or posted")
        void ambiguous() {
            MatcherData d = MatcherData.clean();
            d.bank.clear();
            d.credit("165", 16843, LocalDate.parse("2026-12-28"), null, "MOCKPAY TRANSFER A");
            d.credit("165", 16843, DAY, null, "MOCKPAY TRANSFER B");
            d.credit("142", 16843, DAY, null, "MOCKPAY TRANSFER C");

            ReconOutcome out = d.match();

            BreakDraft b = only(out, BreakType.AMBIGUOUS_MATCH);
            assertThat(b.candidates()).extracting(MatchCandidate::ref).containsExactly("102", "103", "101");
            assertThat(b.candidates()).extracting(MatchCandidate::score).containsExactly(80, 80, 70);
            MatchCandidate first = b.candidates().getFirst();
            assertThat(first.amountMinor()).isEqualTo(16843);
            assertThat(first.date()).isEqualTo(DAY);
            assertThat(first.reasons())
                    .containsExactly(
                            "amount equals payout " + PAYOUT,
                            "value date on the expected day",
                            "text contains MOCKPAY",
                            "no payout reference");
            assertThat(b.candidates().getLast().reasons()).contains("value date 1 business days late");
            assertThat(b.ledgerEffects()).isEqualTo(Map.of("1000", 16843L));
            assertThat(b.suggestedAction()).isEqualTo("PICK_CANDIDATE");
            assertThat(b.expectedBy()).isEqualTo(LocalDate.parse("2026-12-29"));
            assertThat(b.severity()).isEqualTo(Severity.SEV3);
            assertThat(b.rulesTried())
                    .containsExactly(
                            new RuleAttempt(
                                    MatchRule.R2, "NO_REFERENCE", "no bank credit names " + TOKEN + " or its trace id"),
                            new RuleAttempt(
                                    MatchRule.R4,
                                    "AMBIGUOUS",
                                    "3 MOCKPAY credits of 16843 between 2026-12-24 and 2026-12-29"));
            assertThat(out.breaks()).hasSize(1);
            assertThat(out.postings()).isEmpty();
        }

        @Test
        @DisplayName("two referencing credits, one for the exact amount: R2 takes that one")
        void severalReferencesOneExact() {
            MatcherData d = MatcherData.clean();
            d.credit("165", 100, DAY, TOKEN, "MOCKPAY PARTIAL " + TOKEN);

            ReconOutcome out = d.match();

            assertThat(out.matches()).anySatisfy(m -> assertThat(m.bankLineId()).isEqualTo(101L));
            assertThat(only(out, BreakType.UNEXPECTED_BANK_CREDIT).bankLineId()).isEqualTo(102L);
        }

        @Test
        @DisplayName("two referencing credits, neither exact: R2 gives up and R4 looks by amount")
        void severalReferencesNoneExact() {
            MatcherData d = MatcherData.clean();
            d.bank.clear();
            d.credit("165", 100, DAY, TOKEN, "MOCKPAY " + TOKEN);
            d.credit("165", 200, DAY, TOKEN, "MOCKPAY " + TOKEN);

            BreakDraft b = only(d.match(), BreakType.PAYOUT_IN_TRANSIT);

            assertThat(b.rulesTried().getFirst())
                    .isEqualTo(new RuleAttempt(MatchRule.R2, "SEVERAL_REFERENCES", "2 bank credits name " + TOKEN));
        }

        @Test
        @DisplayName("PAYOUT_IN_TRANSIT up to the end of the window, then PAYOUT_OVERDUE")
        void inTransitThenOverdue() {
            MatcherData d = MatcherData.clean();
            d.bank.clear();
            d.statementAsOf = LocalDate.parse("2026-12-29");

            ReconOutcome out = d.match();

            BreakDraft b = only(out, BreakType.PAYOUT_IN_TRANSIT);
            assertThat(b.initialStatus()).isEqualTo(BreakStatus.IN_TRANSIT);
            assertThat(b.expectedBy()).isEqualTo(LocalDate.parse("2026-12-29"));
            assertThat(b.expectedMinor()).isEqualTo(16843);
            assertThat(b.ledgerEffects()).isEmpty();
            assertThat(b.severity()).isEqualTo(Severity.SEV4);
            assertThat(b.rulesTried())
                    .containsExactly(
                            new RuleAttempt(
                                    MatchRule.R2, "NO_REFERENCE", "no bank credit names " + TOKEN + " or its trace id"),
                            new RuleAttempt(
                                    MatchRule.R4,
                                    "NO_CANDIDATE",
                                    "no MOCKPAY credit of 16843 between 2026-12-24 and 2026-12-29"));
            assertThat(out.reconcilingItems())
                    .containsExactly(new ReconcilingItem("IN_TRANSIT", PAYOUT, 16843, LocalDate.parse("2026-12-29")));

            d.statementAsOf = LocalDate.parse("2026-12-30");
            ReconOutcome late = d.match();
            BreakDraft overdue = only(late, BreakType.PAYOUT_OVERDUE);
            assertThat(overdue.initialStatus()).isEqualTo(BreakStatus.OPEN);
            assertThat(overdue.severity()).isEqualTo(Severity.SEV2);
            assertThat(overdue.ledgerEffects()).isEmpty();
            assertThat(late.reconcilingItems()).isEmpty();
        }

        @Test
        @DisplayName("a payout effective on a holiday is expected the next business day and waits for 2 more")
        void holiday() {
            MatcherData d = new MatcherData();
            d.charge(1, "2026-12-23T14:05:00Z", 4999, 175);
            d.payout(PAYOUT, Instant.parse("2026-12-25T00:00:00Z"), TRACE);

            BreakDraft b = only(d.match(), BreakType.PAYOUT_IN_TRANSIT);

            assertThat(b.expectedBy()).isEqualTo(LocalDate.parse("2026-12-30"));
        }

        @Test
        @DisplayName("UNEXPECTED_BANK_CREDIT has no effect and asks for an unidentified receipt (suspense)")
        void unexpectedCredit() {
            MatcherData d = MatcherData.clean();
            BankStatementLine ach = d.credit("142", 25000, DAY, null, "ACH CREDIT SYNTHETIC CUSTOMER CO");

            ReconOutcome out = d.match();

            BreakDraft b = only(out, BreakType.UNEXPECTED_BANK_CREDIT);
            assertThat(b.bankLineId()).isEqualTo(ach.id());
            assertThat(b.actualMinor()).isEqualTo(25000);
            assertThat(b.expectedMinor()).isNull();
            assertThat(b.ledgerEffects()).isEmpty();
            assertThat(b.severity()).isEqualTo(Severity.SEV3);
            assertThat(b.suggestedAction()).isNull();
            assertThat(b.rulesTried()).extracting(RuleAttempt::rule).containsExactly(MatchRule.R2, MatchRule.R4);
            assertThat(out.postings())
                    .containsExactly(
                            new PostingRequest(EntryType.BANK_DEPOSIT, PAYOUT, 101L, 16843, DAY),
                            new PostingRequest(EntryType.UNIDENTIFIED_RECEIPT, null, ach.id(), 25000, DAY));
        }

        @Test
        @DisplayName("UNEXPECTED_BANK_DEBIT lowers 1000: a 698 is a bank fee to book, anything else to investigate")
        void unexpectedDebit() {
            MatcherData d = MatcherData.clean();
            d.debit("698", 3500, "MONTHLY SERVICE FEE");
            d.debit("699", 1200, "MISCELLANEOUS DEBIT");

            ReconOutcome out = d.match();

            List<BreakDraft> debits = out.breaks().stream()
                    .filter(b -> b.type() == BreakType.UNEXPECTED_BANK_DEBIT)
                    .toList();
            assertThat(debits).extracting(BreakDraft::suggestedAction).containsExactly("BOOK_BANK_FEE", "INVESTIGATE");
            assertThat(debits.getFirst().ledgerEffects()).isEqualTo(Map.of("1000", -3500L));
            assertThat(debits.getFirst().actualMinor()).isEqualTo(3500);
            assertThat(debits.getFirst().severity()).isEqualTo(Severity.SEV2);
            assertThat(debits.getFirst().rulesTried())
                    .containsExactly(new RuleAttempt(MatchRule.R2, "DEBIT", "type 698 is a debit, never a payout"));
            assertThat(out.postings()).hasSize(1);
        }

        @Test
        @DisplayName("without a bank statement the bank passes are skipped")
        void noStatement() {
            MatcherData d = MatcherData.clean();
            d.statementAsOf = null;

            ReconOutcome out = d.match();

            assertThat(out.breaks()).isEmpty();
            assertThat(rules(out)).doesNotContain(MatchRule.R2, MatchRule.R4);
            assertThat(out.postings()).isEmpty();
        }

        @Test
        @DisplayName("the bank layer alone skips payouts and lines an earlier pass matched")
        void bankLayerAlone() {
            MatcherData d = MatcherData.clean();
            d.matchedPayouts.add(PAYOUT);
            d.consumedLines.add(101L);

            ReconOutcome out = ReconMatcher.matchBankLayer(d.input());

            assertThat(out.breaks()).isEmpty();
            assertThat(out.matches()).isEmpty();
            assertThat(out.postings()).isEmpty();

            d.matchedPayouts.clear();
            d.consumedLines.clear();
            ReconOutcome fresh = ReconMatcher.matchBankLayer(d.input());
            assertThat(rules(fresh)).containsExactly(MatchRule.R2);
        }
    }

    @Nested
    class SeverityAndOrder {

        @Test
        @DisplayName("SEV1 when an effect or the difference reaches the threshold; the default just below it")
        void sev1() {
            assertThat(ReconMatcher.severity(BreakType.FEE_MISMATCH, 0L, 999_999L, Map.of(), 1_000_000))
                    .isEqualTo(Severity.SEV3);
            assertThat(ReconMatcher.severity(BreakType.FEE_MISMATCH, 0L, 1_000_000L, Map.of(), 1_000_000))
                    .isEqualTo(Severity.SEV1);
            assertThat(ReconMatcher.severity(BreakType.FEE_MISMATCH, 1_000_000L, 0L, Map.of(), 1_000_000))
                    .isEqualTo(Severity.SEV1);
            assertThat(ReconMatcher.severity(BreakType.FEE_MISMATCH, null, 5_000_000L, Map.of(), 1_000_000))
                    .isEqualTo(Severity.SEV3);
            assertThat(ReconMatcher.severity(BreakType.FEE_MISMATCH, 5_000_000L, null, Map.of(), 1_000_000))
                    .isEqualTo(Severity.SEV3);
            assertThat(ReconMatcher.severity(
                            BreakType.FEE_MISMATCH, null, null, Map.of("1100", -1_000_000L), 1_000_000))
                    .isEqualTo(Severity.SEV1);
            assertThat(ReconMatcher.severity(BreakType.FEE_MISMATCH, null, null, Map.of("1100", 999_999L), 1_000_000))
                    .isEqualTo(Severity.SEV3);

            MatcherData d = MatcherData.clean();
            d.debit("699", 1_000_000, "LARGE DEBIT");
            assertThat(only(d.match(), BreakType.UNEXPECTED_BANK_DEBIT).severity())
                    .isEqualTo(Severity.SEV1);
        }

        @Test
        @DisplayName("breaks come out by layer, then type, then reference, whatever the input order")
        void order() {
            MatcherData d = MatcherData.clean();
            d.debit("698", 3500, "FEE");
            d.credit("142", 25000, DAY, null, "ACH");
            d.ledger.remove(3);
            d.ledger.remove(1);

            List<BreakDraft> breaks = d.match().breaks();

            assertThat(breaks)
                    .extracting(BreakDraft::type)
                    .containsExactly(
                            BreakType.MISSING_IN_LEDGER,
                            BreakType.REFUND_NOT_BOOKED,
                            BreakType.UNEXPECTED_BANK_CREDIT,
                            BreakType.UNEXPECTED_BANK_DEBIT);
            assertThat(d.match()).isEqualTo(d.match());
        }

        @Test
        @DisplayName("the end of a payout's arrival window counts business days")
        void expectedBy() {
            SettlementPayout payout = MatcherData.clean().payouts.getFirst();
            assertThat(ReconMatcher.expectedBy(payout, MatcherData.CALENDAR, 2))
                    .isEqualTo(LocalDate.parse("2026-12-29"));
            assertThat(ReconMatcher.expectedBy(payout, MatcherData.CALENDAR, 0)).isEqualTo(DAY);
        }
    }

    @Nested
    class Records {

        @Test
        @DisplayName("records reject what cannot happen")
        void validation() {
            assertThatThrownBy(() -> new PostingRequest(EntryType.CAPTURE, null, 1L, 1, DAY))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new PostingRequest(EntryType.BANK_DEPOSIT, null, 1L, 0, DAY))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() ->
                            new MatchResult(BreakLayer.L1, MatchRule.R1, null, null, null, null, 0, 101, Map.of()))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(
                            () -> new MatchResult(BreakLayer.L1, MatchRule.R1, null, null, null, null, 0, -1, Map.of()))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new ReconPolicy(-1, 1, java.time.LocalTime.NOON))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new ReconPolicy(0, 0, java.time.LocalTime.NOON))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(
                            () -> new LedgerItem(entry(1), EntryType.CAPTURE, null, null, null, 100, 10, 80, PAYOUT_AT))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThat(new PostingRequest(EntryType.UNIDENTIFIED_RECEIPT, null, 1L, 1, DAY).amountMinor())
                    .isEqualTo(1);
            assertThat(new MatchResult(BreakLayer.L1, MatchRule.R1, null, null, null, null, 0, 0, Map.of()).score())
                    .isZero();
            assertThat(new ReconPolicy(0, 1, java.time.LocalTime.NOON).arrivalWindowBusinessDays())
                    .isZero();
        }

        @Test
        @DisplayName("break amounts: the difference when both sides are known, otherwise the side that is")
        void breakAmount() {
            assertThat(BreakDraft.amount(100L, 70L)).isEqualTo(30);
            assertThat(BreakDraft.amount(null, -70L)).isEqualTo(70);
            assertThat(BreakDraft.amount(-100L, null)).isEqualTo(100);
            assertThat(BreakDraft.amount(null, null)).isZero();
        }

        @Test
        @DisplayName("break types carry the ADR 0007 taxonomy; open statuses and claims are known")
        void taxonomy() {
            assertThat(BreakType.values()).hasSize(18);
            assertThat(BreakType.PAYOUT_IN_TRANSIT.slaBusinessDays()).isNull();
            assertThat(BreakType.FEE_MISMATCH.slaBusinessDays()).isEqualTo(5);
            assertThat(BreakType.DISPUTE_NOT_BOOKED.owner()).isEqualTo(OwnerTeam.RISK);
            assertThat(BreakType.CASH_VARIANCE.layer()).isEqualTo(BreakLayer.L3);
            assertThat(BreakType.SUSPENSE_AGED.defaultSeverity()).isEqualTo(Severity.SEV2);
            assertThat(java.util.Arrays.stream(BreakStatus.values()).filter(BreakStatus::isOpen))
                    .containsExactly(
                            BreakStatus.OPEN,
                            BreakStatus.IN_TRANSIT,
                            BreakStatus.INVESTIGATING,
                            BreakStatus.PENDING_APPROVAL);
            assertThat(java.util.Arrays.stream(ResolutionCode.values()).filter(ResolutionCode::isClaim))
                    .containsExactly(ResolutionCode.PSP_ERROR_CLAIMED, ResolutionCode.BANK_ERROR_CLAIMED);
        }
    }
}
