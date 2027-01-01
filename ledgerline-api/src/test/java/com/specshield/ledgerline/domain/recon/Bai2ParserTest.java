package com.specshield.ledgerline.domain.recon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.specshield.ledgerline.domain.recon.Bai2ValidationException.Reason;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class Bai2ParserTest {

    static final String FIXTURE = ReconFixtures.bai2();

    /** Replaces exactly one occurrence of {@code from} in the fixture. */
    static String mutate(String from, String to) {
        assertThat(FIXTURE.indexOf(from)).as("fixture contains " + from).isNotNegative();
        assertThat(FIXTURE.indexOf(from, FIXTURE.indexOf(from) + 1))
                .as("only once: " + from)
                .isNegative();
        return FIXTURE.replace(from, to);
    }

    static void rejects(String bai2, Reason reason, int record) {
        assertThatThrownBy(() -> Bai2Parser.parse(bai2)).isInstanceOfSatisfying(Bai2ValidationException.class, e -> {
            assertThat(e.reason()).isEqualTo(reason);
            assertThat(e.record()).isEqualTo(record);
            assertThat(e.getMessage()).startsWith(reason + " at record " + record + ": ");
        });
    }

    @Test
    @DisplayName("parses the fixture: header, group, balances and three lines with their continuation")
    void parsesFixture() {
        BankStatement s = Bai2Parser.parse(FIXTURE);

        assertThat(s.format()).isEqualTo(BankFormat.BAI2);
        assertThat(s.senderId()).isEqualTo("SYNTHBK1");
        assertThat(s.receiverId()).isEqualTo("LEDGERLN");
        assertThat(s.creationDate()).isEqualTo(LocalDate.parse("2026-12-28"));
        assertThat(s.creationTime()).isEqualTo(LocalTime.of(6, 15));
        assertThat(s.fileId()).isEqualTo("001");
        assertThat(s.accountRef()).isEqualTo("000123456789");
        assertThat(s.asOfDate()).isEqualTo(LocalDate.parse("2026-12-24"));
        assertThat(s.groupStatus()).isEqualTo(1);
        assertThat(s.asOfModifier()).isEqualTo(2);
        assertThat(s.openingLedgerMinor()).isEqualTo(1_500_000);
        assertThat(s.closingLedgerMinor()).isEqualTo(1_538_343);
        assertThat(s.creditsMinor()).isEqualTo(41_843);
        assertThat(s.debitsMinor()).isEqualTo(3_500);
        assertThat(s.creditCount()).isEqualTo(2);
        assertThat(s.debitCount()).isEqualTo(1);

        BankStatementLine payout = s.lines().getFirst();
        assertThat(payout.lineNo()).isEqualTo(1);
        assertThat(payout.typeCode()).isEqualTo("165");
        assertThat(payout.direction()).isEqualTo(Direction.CREDIT);
        assertThat(payout.amountMinor()).isEqualTo(16_843);
        assertThat(payout.valueDate()).isEqualTo(LocalDate.parse("2026-12-24"));
        assertThat(payout.bankRef()).isEqualTo("P0000001");
        assertThat(payout.customerRef()).isEqualTo("PO-7F3A9C21");
        assertThat(payout.text()).isEqualTo("MOCKPAY TRANSFER PO-7F3A9C21 LEDGERLINE DEMO");
        assertThat(payout.continuations()).containsExactly("TRACE 000000010000001");
        assertThat(payout.fullText()).isEqualTo("MOCKPAY TRANSFER PO-7F3A9C21 LEDGERLINE DEMO TRACE 000000010000001");
        assertThat(s.lines().get(1).customerRef()).isNull();
        assertThat(s.lines().get(1).continuations()).isEmpty();
        BankStatementLine fee = s.lines().get(2);
        assertThat(fee.direction()).isEqualTo(Direction.DEBIT);
        assertThat(fee.signedAmountMinor()).isEqualTo(-3_500);
        assertThat(fee.lineNo()).isEqualTo(3);
    }

    @Test
    @DisplayName("tolerates CRLF, trailing slashes on 16 and 88, zero-padded and plus-signed amounts")
    void tolerant() {
        String variant = FIXTURE.replace("\n", "\r\n")
                .replace("LEDGERLINE DEMO\r\n", "LEDGERLINE DEMO/\r\n")
                .replace("88,TRACE 000000010000001", "88,TRACE 000000010000001/")
                .replace("16,142,25000,", "16,142,+0025000,")
                .replace("010,1500000,", "010,+1500000,");
        assertThat(Bai2Parser.parse(variant)).isEqualTo(Bai2Parser.parse(FIXTURE));
    }

    @Test
    @DisplayName("funds type V supplies the value date; other funds types keep the as-of date")
    void fundsTypes() {
        BankStatement v = Bai2Parser.parse(mutate("16,142,25000,0,A0000002,", "16,142,25000,V,261228,0900,A0000002,"));
        assertThat(v.lines().get(1).valueDate()).isEqualTo(LocalDate.parse("2026-12-28"));
        assertThat(v.lines().get(1).bankRef()).isEqualTo("A0000002");

        BankStatement s = Bai2Parser.parse(mutate("16,142,25000,0,A0000002,", "16,142,25000,S,25000,0,0,A0000002,"));
        assertThat(s.lines().get(1).bankRef()).isEqualTo("A0000002");
        assertThat(s.lines().get(1).valueDate()).isEqualTo(LocalDate.parse("2026-12-24"));

        BankStatement d = Bai2Parser.parse(mutate("16,142,25000,0,A0000002,", "16,142,25000,D,1,1,25000,A0000002,"));
        assertThat(d.lines().get(1).bankRef()).isEqualTo("A0000002");
        BankStatement d2 =
                Bai2Parser.parse(mutate("16,142,25000,0,A0000002,", "16,142,25000,D,2,1,20000,2,5000,A0000002,"));
        assertThat(d2.lines().get(1).bankRef()).isEqualTo("A0000002");
        assertThat(d2.lines().get(1).customerRef()).isNull();

        for (String funds : List.of("1", "2", "Z", "")) {
            BankStatement other =
                    Bai2Parser.parse(mutate("16,142,25000,0,A0000002,", "16,142,25000," + funds + ",A0000002,"));
            assertThat(other.lines().get(1).bankRef()).as(funds).isEqualTo("A0000002");
        }
        rejects(mutate("16,142,25000,0,A0000002,", "16,142,25000,Q,A0000002,"), Reason.MALFORMED_RECORD, 6);
    }

    @Test
    @DisplayName("an 88 right after the 03 continues the account summary; commas in 16 text are kept")
    void continuationsAndCommas() {
        String split = mutate(",100,41843,2,,400,3500,1,/", "/\n88,100,41843,2,,400,3500,1,/")
                .replace("49,3129029,6/", "49,3129029,7/")
                .replace("98,3129029,1,8/", "98,3129029,1,9/")
                .replace("99,3129029,1,10/", "99,3129029,1,11/");
        BankStatement s = Bai2Parser.parse(split);
        assertThat(s.creditsMinor()).isEqualTo(41_843);

        BankStatement commas = Bai2Parser.parse(mutate("MONTHLY SERVICE FEE", "MONTHLY SERVICE FEE, DECEMBER"));
        assertThat(commas.lines().get(2).text()).isEqualTo("MONTHLY SERVICE FEE, DECEMBER");
        BankStatement noText = Bai2Parser.parse(mutate(",,MONTHLY SERVICE FEE", ","));
        assertThat(noText.lines().get(2).text()).isEmpty();
        BankStatement empty88 = Bai2Parser.parse(mutate("88,TRACE 000000010000001", "88"));
        assertThat(empty88.lines().getFirst().continuations()).containsExactly("");
        assertThat(empty88.lines().getFirst().fullText()).isEqualTo("MOCKPAY TRANSFER PO-7F3A9C21 LEDGERLINE DEMO");
    }

    @Test
    @DisplayName("CONTROL_TOTAL_MISMATCH_49")
    void total49() {
        rejects(mutate("49,3129029,6/", "49,3129030,6/"), Reason.CONTROL_TOTAL_MISMATCH_49, 8);
    }

    @Test
    @DisplayName("RECORD_COUNT_MISMATCH_49")
    void count49() {
        rejects(mutate("49,3129029,6/", "49,3129029,5/"), Reason.RECORD_COUNT_MISMATCH_49, 8);
    }

    @Test
    @DisplayName("CONTROL_TOTAL_MISMATCH_98")
    void total98() {
        rejects(mutate("98,3129029,1,8/", "98,3129028,1,8/"), Reason.CONTROL_TOTAL_MISMATCH_98, 9);
    }

    @Test
    @DisplayName("RECORD_COUNT_MISMATCH_98")
    void count98() {
        rejects(mutate("98,3129029,1,8/", "98,3129029,1,9/"), Reason.RECORD_COUNT_MISMATCH_98, 9);
    }

    @Test
    @DisplayName("CONTROL_TOTAL_MISMATCH_99")
    void total99() {
        rejects(mutate("99,3129029,1,10/", "99,0,1,10/"), Reason.CONTROL_TOTAL_MISMATCH_99, 10);
    }

    @Test
    @DisplayName("RECORD_COUNT_MISMATCH_99")
    void count99() {
        rejects(mutate("99,3129029,1,10/", "99,3129029,1,11/"), Reason.RECORD_COUNT_MISMATCH_99, 10);
    }

    @Test
    @DisplayName("SUMMARY_MISMATCH_100, on the amount or the item count")
    void summary100() {
        rejects(mutate(",100,41843,2,", ",100,41844,2,"), Reason.SUMMARY_MISMATCH_100, 3);
        rejects(mutate(",100,41843,2,", ",100,41843,3,"), Reason.SUMMARY_MISMATCH_100, 3);
    }

    @Test
    @DisplayName("SUMMARY_MISMATCH_400, on the amount or the item count")
    void summary400() {
        rejects(mutate(",400,3500,1,", ",400,3501,1,"), Reason.SUMMARY_MISMATCH_400, 3);
        rejects(mutate(",400,3500,1,", ",400,3500,2,"), Reason.SUMMARY_MISMATCH_400, 3);
    }

    @Test
    @DisplayName("BALANCE_IDENTITY_FAILED")
    void balanceIdentity() {
        rejects(mutate(",015,1538343,", ",015,1538344,"), Reason.BALANCE_IDENTITY_FAILED, 3);
    }

    @Test
    @DisplayName("UNKNOWN_RECORD")
    void unknownRecord() {
        rejects(mutate("16,698,3500", "17,698,3500"), Reason.UNKNOWN_RECORD, 7);
        rejects("XX,1/\n", Reason.UNKNOWN_RECORD, 1);
        assertThatThrownBy(() -> Bai2Parser.parse(",1/\n"))
                .hasMessage("UNKNOWN_RECORD at record 1: unknown record type ");
        assertThatThrownBy(() -> Bai2Parser.parse("XX/\n"))
                .hasMessage("UNKNOWN_RECORD at record 1: unknown record type XX/");
    }

    @Test
    @DisplayName("MALFORMED_RECORD: wrong order, bad fields, bad amounts and truncated records")
    void malformed() {
        rejects(mutate("02,LEDGERLN", "03,LEDGERLN"), Reason.MALFORMED_RECORD, 2);
        rejects(mutate(",,2/\n02", ",,3/\n02"), Reason.MALFORMED_RECORD, 1);
        rejects(mutate("01,SYNTHBK1,LEDGERLN,261228,0615,001,80,,2/", "01,SYNTHBK1/"), Reason.MALFORMED_RECORD, 1);
        rejects(mutate(",261228,0615,", ",261299,0615,"), Reason.MALFORMED_RECORD, 1);
        rejects(mutate(",261228,0615,", ",261228,2575,"), Reason.MALFORMED_RECORD, 1);
        rejects(mutate("02,LEDGERLN,SYNTHBK1,1,261224,,USD,2/", "02,LEDGERLN,SYNTHBK1/"), Reason.MALFORMED_RECORD, 2);
        rejects(mutate(",,USD,2/", ",,EUR,2/"), Reason.MALFORMED_RECORD, 2);
        rejects(mutate(",,USD,2/", ",,USD,X/"), Reason.MALFORMED_RECORD, 2);
        rejects(
                mutate("03,000123456789,USD,010,1500000,,,015,1538343,,,100,41843,2,,400,3500,1,/", "03,000123456789/"),
                Reason.MALFORMED_RECORD,
                3);
        rejects(mutate(",400,3500,1,/", ",400,3500/"), Reason.MALFORMED_RECORD, 3);
        assertThatThrownBy(() -> Bai2Parser.parse(mutate(",400,3500,1,/", ",400,3500/")))
                .hasMessageEndingWith(": 03 summary is truncated");
        String bare03 = mutate(
                "03,000123456789,USD,010,1500000,,,015,1538343,,,100,41843,2,,400,3500,1,/", "03,000123456789,USD/");
        assertThatThrownBy(() -> Bai2Parser.parse(bare03)).hasMessageEndingWith(": 03 has no 010 summary");
        rejects(mutate("010,1500000,,,", "011,1500000,,,"), Reason.MALFORMED_RECORD, 3);
        rejects(mutate("015,1538343,,,", "016,1538343,,,"), Reason.MALFORMED_RECORD, 3);
        rejects(mutate(",100,41843,2,,", ",101,41843,2,,"), Reason.MALFORMED_RECORD, 3);
        rejects(mutate(",400,3500,1,", ",401,3500,1,"), Reason.MALFORMED_RECORD, 3);
        rejects(mutate("16,142,25000,", "16,142,-25000,"), Reason.MALFORMED_RECORD, 6);
        rejects(mutate("16,142,25000,", "16,142,0,"), Reason.MALFORMED_RECORD, 6);
        rejects(mutate("16,142,25000,", "16,142,99999999999999999999,"), Reason.MALFORMED_RECORD, 6);
        rejects(mutate("16,142,25000,", "16,099,25000,"), Reason.MALFORMED_RECORD, 6);
        rejects(mutate("16,142,25000,", "16,700,25000,"), Reason.MALFORMED_RECORD, 6);
        rejects(mutate("16,698,3500,0,S0000003,,MONTHLY SERVICE FEE", "16,698,3500,0"), Reason.MALFORMED_RECORD, 7);
        rejects(mutate("49,3129029,6/", "49,3129029/"), Reason.MALFORMED_RECORD, 8);
        rejects(FIXTURE + "99,3129029,1,10/\n", Reason.MALFORMED_RECORD, 11);
        rejects(FIXTURE.substring(0, FIXTURE.indexOf("99,")), Reason.MALFORMED_RECORD, 10);
        rejects("", Reason.MALFORMED_RECORD, 1);
    }

    @Test
    @DisplayName("MULTI_ACCOUNT_UNSUPPORTED for a second account or a second group")
    void multiAccount() {
        String secondAccount = mutate("49,3129029,6/\n", "49,3129029,6/\n03,000999999999,USD,010,0,,,015,0,,,/\n");
        rejects(secondAccount, Reason.MULTI_ACCOUNT_UNSUPPORTED, 9);
        assertThatThrownBy(() -> Bai2Parser.parse(secondAccount))
                .hasMessageContaining("multi-account files are not supported in the demo");
        String secondGroup = mutate("98,3129029,1,8/\n", "98,3129029,1,8/\n02,LEDGERLN,SYNTHBK1,1,261224,,USD,2/\n");
        rejects(secondGroup, Reason.MULTI_ACCOUNT_UNSUPPORTED, 10);
    }
}
