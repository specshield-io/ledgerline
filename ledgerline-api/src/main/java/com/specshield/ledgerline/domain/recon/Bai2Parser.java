package com.specshield.ledgerline.domain.recon;

import com.specshield.ledgerline.domain.recon.Bai2ValidationException.Reason;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Parses the BAI2 subset of ADR 0007, D6c and enforces its control totals. Accepts CRLF, an optional trailing slash on
 * 16 and 88 records, zero-padded and {@code +}-signed amounts, and 88 continuations. Requires exactly one group and one
 * account, in the order 01, 02, 03, (16|88)*, 49, 98, 99.
 */
public final class Bai2Parser {

    private static final Set<String> KNOWN = Set.of("01", "02", "03", "16", "88", "49", "98", "99");

    private Bai2Parser() {}

    /** @throws Bai2ValidationException with a reason code and the 1-based record of the first problem */
    public static BankStatement parse(String content) {
        return new State(Csv.lines(content)).parse();
    }

    /** One amount and item count from the 03 record. */
    private record Summary(long amount, long count) {}

    private static final class State {
        private final List<String> records;
        private int pos;

        State(List<String> records) {
            this.records = records;
        }

        BankStatement parse() {
            // 01 file header
            String[] header = fields(expect("01"));
            if (header.length < 9 || !header[8].equals("2")) {
                throw malformed(pos, "01 must have 9 fields and version 2");
            }
            String sender = header[1];
            String receiver = header[2];
            LocalDate creationDate = date(header[3], pos);
            LocalTime creationTime = time(header[4], pos);
            String fileId = header[5];

            // 02 group header
            String[] group = fields(expect("02"));
            if (group.length < 8) {
                throw malformed(pos, "02 must have 8 fields");
            }
            Integer groupStatus = optionalInt(group[3], pos);
            LocalDate asOfDate = date(group[4], pos);
            Integer asOfModifier = optionalInt(group[7], pos);
            if (!group[6].isEmpty() && !group[6].equals("USD")) {
                throw malformed(pos, "currency must be USD");
            }

            // 03 account identifier and summary, possibly continued by 88 records
            int accountStart = pos + 1;
            StringBuilder account = new StringBuilder(stripSlash(expect("03")));
            while (peek("88")) {
                account.append(',').append(continuation(records.get(pos)));
                pos++;
            }
            String[] acct = account.toString().split(",", -1);
            if (acct.length < 3) {
                throw malformed(accountStart, "03 must name an account and currency");
            }
            String accountRef = acct[1];
            Map<String, Summary> summaries = summaries(acct, accountStart);
            long accountTotal = 0;
            for (Summary summary : summaries.values()) {
                accountTotal = Math.addExact(accountTotal, summary.amount());
            }

            // 16 transaction details, each with its 88 continuations
            List<BankStatementLine> lines = new ArrayList<>();
            while (peek("16")) {
                int recordNo = pos + 1;
                BankStatementLine line = detail(records.get(pos), lines.size() + 1, asOfDate, recordNo);
                pos++;
                List<String> continuations = new ArrayList<>();
                while (peek("88")) {
                    continuations.add(continuation(records.get(pos)));
                    pos++;
                }
                lines.add(new BankStatementLine(
                        null,
                        line.lineNo(),
                        line.typeCode(),
                        line.direction(),
                        line.amountMinor(),
                        line.valueDate(),
                        line.bankRef(),
                        line.customerRef(),
                        line.text(),
                        continuations));
                accountTotal = Math.addExact(accountTotal, line.amountMinor());
            }

            // 49 account trailer
            String[] trailer = fields(expect("49"));
            int accountRecords = pos - accountStart + 1;
            if (peek("03")) {
                throw new Bai2ValidationException(
                        Reason.MULTI_ACCOUNT_UNSUPPORTED, pos + 1, "multi-account files are not supported in the demo");
            }
            String[] groupTrailer = fields(expect("98"));
            int groupRecords = pos - 1;
            if (peek("02")) {
                throw new Bai2ValidationException(
                        Reason.MULTI_ACCOUNT_UNSUPPORTED, pos + 1, "multi-account files are not supported in the demo");
            }
            String[] fileTrailer = fields(expect("99"));
            int fileRecords = pos;
            if (pos < records.size()) {
                throw malformed(pos + 1, "nothing may follow the 99 record");
            }

            long opening = required(summaries, "010", accountStart).amount();
            long closing = required(summaries, "015", accountStart).amount();
            Summary credits = required(summaries, "100", accountStart);
            Summary debits = required(summaries, "400", accountStart);
            long creditTotal = BankStatement.creditsMinor(lines);
            long debitTotal = BankStatement.debitsMinor(lines);
            long creditCount = lines.stream()
                    .filter(l -> l.direction() == Direction.CREDIT)
                    .count();
            long debitCount = lines.size() - creditCount;
            if (credits.amount() != creditTotal || credits.count() != creditCount) {
                throw new Bai2ValidationException(
                        Reason.SUMMARY_MISMATCH_100,
                        accountStart,
                        "100 says " + credits.amount() + " in " + credits.count() + " items, the 16 records have "
                                + creditTotal + " in " + creditCount);
            }
            if (debits.amount() != debitTotal || debits.count() != debitCount) {
                throw new Bai2ValidationException(
                        Reason.SUMMARY_MISMATCH_400,
                        accountStart,
                        "400 says " + debits.amount() + " in " + debits.count() + " items, the 16 records have "
                                + debitTotal + " in " + debitCount);
            }
            long expectedClosing = Math.subtractExact(Math.addExact(opening, creditTotal), debitTotal);
            if (expectedClosing != closing) {
                throw new Bai2ValidationException(
                        Reason.BALANCE_IDENTITY_FAILED,
                        accountStart,
                        "opening " + opening + " + credits - debits = " + expectedClosing + ", closing is " + closing);
            }
            int trailerRecord = accountStart + accountRecords - 1;
            check(trailer, 1, accountTotal, Reason.CONTROL_TOTAL_MISMATCH_49, trailerRecord);
            check(trailer, 2, accountRecords, Reason.RECORD_COUNT_MISMATCH_49, trailerRecord);
            check(groupTrailer, 1, accountTotal, Reason.CONTROL_TOTAL_MISMATCH_98, trailerRecord + 1);
            check(groupTrailer, 3, groupRecords, Reason.RECORD_COUNT_MISMATCH_98, trailerRecord + 1);
            check(fileTrailer, 1, accountTotal, Reason.CONTROL_TOTAL_MISMATCH_99, fileRecords);
            check(fileTrailer, 3, fileRecords, Reason.RECORD_COUNT_MISMATCH_99, fileRecords);

            return new BankStatement(
                    BankFormat.BAI2,
                    sender,
                    receiver,
                    creationDate,
                    creationTime,
                    fileId,
                    accountRef,
                    asOfDate,
                    groupStatus,
                    asOfModifier,
                    opening,
                    closing,
                    lines);
        }

        /** The next record, which must have this code; advances past it. */
        private String expect(String code) {
            if (pos >= records.size()) {
                throw malformed(pos + 1, "expected a " + code + " record, the file ended");
            }
            String record = records.get(pos);
            String actual = code(record);
            if (!KNOWN.contains(actual)) {
                throw new Bai2ValidationException(Reason.UNKNOWN_RECORD, pos + 1, "unknown record type " + actual);
            }
            if (!actual.equals(code)) {
                throw malformed(pos + 1, "expected a " + code + " record, found " + actual);
            }
            pos++;
            return record;
        }

        private boolean peek(String code) {
            return pos < records.size() && code(records.get(pos)).equals(code);
        }

        private static String code(String record) {
            int comma = record.indexOf(',');
            return comma < 0 ? record : record.substring(0, comma);
        }

        private static String[] fields(String record) {
            return stripSlash(record).split(",", -1);
        }

        private Map<String, Summary> summaries(String[] acct, int recordNo) {
            Map<String, Summary> summaries = new HashMap<>();
            try {
                int i = 3;
                while (i < acct.length && !acct[i].isEmpty()) {
                    // A summary is type, amount, item count, then the funds type: all three must be present.
                    if (i + 2 >= acct.length) {
                        throw malformed(recordNo, "03 summary is truncated");
                    }
                    String type = acct[i];
                    long amount = amount(acct[i + 1], recordNo, true);
                    long count = acct[i + 2].isEmpty() ? 0 : amount(acct[i + 2], recordNo, false);
                    i = afterFundsType(acct, i + 3, recordNo);
                    summaries.put(type, new Summary(amount, count));
                }
            } catch (ArrayIndexOutOfBoundsException e) {
                throw malformed(recordNo, "03 summary is truncated");
            }
            return summaries;
        }

        private BankStatementLine detail(String record, int lineNo, LocalDate asOfDate, int recordNo) {
            String[] f = stripSlash(record).split(",", -1);
            try {
                String typeCode = f[1];
                Direction direction;
                try {
                    direction = Direction.ofTypeCode(typeCode);
                } catch (IllegalArgumentException e) {
                    throw malformed(recordNo, e.getMessage());
                }
                long amount = amount(f[2], recordNo, false);
                LocalDate valueDate = f[3].equals("V") ? date(f[4], recordNo) : asOfDate;
                int i = afterFundsType(f, 3, recordNo);
                String bankRef = f[i];
                String customerRef = f[i + 1].isEmpty() ? null : f[i + 1];
                // Reading f[i + 1] above guarantees f.length >= i + 2; the text is everything after it, commas kept.
                String text = String.join(",", Arrays.copyOfRange(f, i + 2, f.length));
                if (amount == 0) {
                    throw malformed(recordNo, "16 amount must be positive");
                }
                return new BankStatementLine(
                        null, lineNo, typeCode, direction, amount, valueDate, bankRef, customerRef, text, List.of());
            } catch (ArrayIndexOutOfBoundsException e) {
                throw malformed(recordNo, "16 record is truncated");
            }
        }

        /** The index after a funds type and its extra fields: V has a date and time, S three amounts, D pairs. */
        private int afterFundsType(String[] f, int at, int recordNo) {
            String funds = f[at];
            return switch (funds) {
                case "", "0", "1", "2", "Z" -> at + 1;
                case "V" -> at + 3;
                case "S" -> at + 4;
                case "D" -> at + 2 + 2 * (int) amount(f[at + 1], recordNo, false);
                default -> throw malformed(recordNo, "unknown funds type " + funds);
            };
        }

        private static Summary required(Map<String, Summary> summaries, String type, int recordNo) {
            Summary summary = summaries.get(type);
            if (summary == null) {
                throw malformed(recordNo, "03 has no " + type + " summary");
            }
            return summary;
        }

        private static void check(String[] f, int index, long expected, Reason reason, int recordNo) {
            long declared;
            try {
                declared = amount(f[index], recordNo, true);
            } catch (ArrayIndexOutOfBoundsException e) {
                throw malformed(recordNo, "trailer is truncated");
            }
            if (declared != expected) {
                throw new Bai2ValidationException(
                        reason, recordNo, "declared " + declared + ", recomputed " + expected);
            }
        }

        /** Integer cents; leading zeros and a {@code +} are accepted, a minus sign only where signed. */
        private static long amount(String value, int recordNo, boolean signed) {
            if (!value.matches(signed ? "[+-]?[0-9]+" : "\\+?[0-9]+")) {
                throw malformed(recordNo, "not an amount: '" + value + "'");
            }
            try {
                return Long.parseLong(value);
            } catch (NumberFormatException e) {
                throw malformed(recordNo, "amount out of range: " + value);
            }
        }

        private static Integer optionalInt(String value, int recordNo) {
            return value.isEmpty() ? null : (int) amount(value, recordNo, false);
        }

        private static LocalDate date(String yymmdd, int recordNo) {
            try {
                return LocalDate.parse(yymmdd, Bai2Writer.YYMMDD);
            } catch (DateTimeException e) {
                throw malformed(recordNo, "not a YYMMDD date: " + yymmdd);
            }
        }

        private static LocalTime time(String hhmm, int recordNo) {
            if (hhmm.isEmpty()) {
                return null;
            }
            try {
                return LocalTime.parse(hhmm, Bai2Writer.HHMM);
            } catch (DateTimeException e) {
                throw malformed(recordNo, "not an HHMM time: " + hhmm);
            }
        }

        /** The payload of an 88 record, after {@code "88,"} and without an optional trailing slash. */
        private static String continuation(String record) {
            return record.startsWith("88,") ? stripSlash(record.substring(3)) : "";
        }

        private static String stripSlash(String record) {
            return record.endsWith("/") ? record.substring(0, record.length() - 1) : record;
        }

        private static Bai2ValidationException malformed(int recordNo, String message) {
            return new Bai2ValidationException(Reason.MALFORMED_RECORD, recordNo, message);
        }
    }
}
