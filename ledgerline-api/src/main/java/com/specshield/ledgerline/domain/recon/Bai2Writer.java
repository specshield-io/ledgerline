package com.specshield.ledgerline.domain.recon;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Writes the BAI2 subset of ADR 0007, D6c: one group, one account, records 01, 02, 03, 16, 88, 49, 98 and 99. Amounts
 * are unsigned integer cents on 16 records; balances may be negative. Control totals are the algebraic sum of every 03
 * and 16 amount; record counts are inclusive and include 88 records.
 */
public final class Bai2Writer {

    static final DateTimeFormatter YYMMDD = DateTimeFormatter.ofPattern("yyMMdd");
    static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HHmm");

    private Bai2Writer() {}

    public static String write(BankStatement s, Bai2Options options) {
        String end = options.slashAfterText() ? "/" : "";
        List<String> account = new ArrayList<>();
        account.add("03," + s.accountRef() + ",USD,010," + s.openingLedgerMinor() + ",,,015," + s.closingLedgerMinor()
                + ",,,100," + s.creditsMinor() + "," + s.creditCount() + ",,400," + s.debitsMinor() + ","
                + s.debitCount() + ",/");
        long accountTotal = Math.addExact(
                Math.addExact(s.openingLedgerMinor(), s.closingLedgerMinor()),
                Math.addExact(s.creditsMinor(), s.debitsMinor()));
        for (BankStatementLine line : s.lines()) {
            account.add("16," + line.typeCode() + "," + line.amountMinor() + ",0," + line.bankRef() + ","
                    + (line.customerRef() == null ? "" : line.customerRef()) + "," + line.text() + end);
            for (String continuation : line.continuations()) {
                account.add("88," + continuation + end);
            }
            accountTotal = Math.addExact(accountTotal, line.amountMinor());
        }
        account.add("49," + accountTotal + "," + (account.size() + 1) + "/");

        StringBuilder sb = new StringBuilder();
        sb.append("01,")
                .append(s.senderId())
                .append(',')
                .append(s.receiverId())
                .append(',')
                .append(date(s.creationDate()))
                .append(',')
                .append(time(s.creationTime()))
                .append(',')
                .append(s.fileId())
                .append(',')
                .append(options.physicalRecordLength())
                .append(",,2/\n");
        sb.append("02,")
                .append(s.receiverId())
                .append(',')
                .append(s.senderId())
                .append(',')
                .append(s.groupStatus() == null ? "" : s.groupStatus())
                .append(',')
                .append(date(s.asOfDate()))
                .append(",,USD,")
                .append(s.asOfModifier() == null ? "" : s.asOfModifier())
                .append("/\n");
        for (String record : account) {
            sb.append(record).append('\n');
        }
        // 98 counts 02 through 98; 99 counts 01 through 99.
        sb.append("98,")
                .append(accountTotal)
                .append(",1,")
                .append(account.size() + 2)
                .append("/\n");
        sb.append("99,")
                .append(accountTotal)
                .append(",1,")
                .append(account.size() + 4)
                .append("/\n");
        return sb.toString();
    }

    private static String date(LocalDate date) {
        return date == null ? "" : YYMMDD.format(date);
    }

    private static String time(LocalTime time) {
        return time == null ? "" : HHMM.format(time);
    }
}
