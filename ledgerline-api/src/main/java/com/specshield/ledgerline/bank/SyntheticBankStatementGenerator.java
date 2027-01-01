package com.specshield.ledgerline.bank;

import com.specshield.ledgerline.application.BankStatementSource;
import com.specshield.ledgerline.domain.recon.Bai2Options;
import com.specshield.ledgerline.domain.recon.Bai2Writer;
import com.specshield.ledgerline.domain.recon.BankActivity;
import com.specshield.ledgerline.domain.recon.BankCsvWriter;
import com.specshield.ledgerline.domain.recon.BankFormat;
import com.specshield.ledgerline.domain.recon.BankStatement;
import com.specshield.ledgerline.domain.recon.BankStatementLine;
import com.specshield.ledgerline.domain.recon.BusinessCalendar;
import com.specshield.ledgerline.domain.recon.Direction;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Writes "SYNTHETIC BANK" statements (ADR 0007, D6c and D6d) for one account and day, in BAI2 or CSV. The file is
 * created at 06:15 on the next business day; the closing balance is the opening balance plus credits minus debits, the
 * direction of each line coming from its type code. Synthetic data only, and off unless {@code ledgerline.recon.enabled}.
 */
@Component
@ConditionalOnProperty(name = "ledgerline.recon.enabled", havingValue = "true")
public class SyntheticBankStatementGenerator implements BankStatementSource {

    public static final String SENDER = "SYNTHBK1";
    public static final String RECEIVER = "LEDGERLN";
    static final String FILE_ID = "001";
    static final LocalTime CREATION_TIME = LocalTime.of(6, 15);
    static final int UPDATE = 1;
    static final int CORRECTION = 3;
    static final int FINAL_PREVIOUS_DAY = 2;
    private static final DateTimeFormatter FILE_DATE = DateTimeFormatter.BASIC_ISO_DATE;

    private final BusinessCalendar calendar;

    public SyntheticBankStatementGenerator(BusinessCalendar calendar) {
        this.calendar = calendar;
    }

    /** {@code synthetic_bank_<accountRef>_<yyyyMMdd>.bai2|.csv}, with {@code _correction} for a BAI2 correction. */
    public static String fileName(String accountRef, LocalDate asOfDate, BankFormat format, int groupStatus) {
        String base = "synthetic_bank_" + accountRef + "_" + FILE_DATE.format(asOfDate);
        if (format == BankFormat.CSV) {
            return base + ".csv";
        }
        return base + (groupStatus == CORRECTION ? "_correction" : "") + ".bai2";
    }

    @Override
    public GeneratedBankStatement generate(BankStatementRequest request) {
        int groupStatus = request.groupStatus() == null ? UPDATE : request.groupStatus();
        List<BankStatementLine> lines = new ArrayList<>();
        long closing = request.openingMinor();
        for (BankActivity a : request.lines()) {
            BankStatementLine line = new BankStatementLine(
                    null,
                    lines.size() + 1,
                    a.typeCode(),
                    Direction.ofTypeCode(a.typeCode()),
                    a.amountMinor(),
                    a.valueDate(),
                    a.bankRef(),
                    a.customerRef(),
                    a.text(),
                    a.continuations());
            lines.add(line);
            closing = Math.addExact(closing, line.signedAmountMinor());
        }
        BankStatement statement = new BankStatement(
                request.format(),
                SENDER,
                RECEIVER,
                calendar.nextBusinessDay(request.asOfDate()),
                CREATION_TIME,
                FILE_ID,
                request.accountRef(),
                request.asOfDate(),
                groupStatus,
                FINAL_PREVIOUS_DAY,
                request.openingMinor(),
                closing,
                lines);
        String content = request.format() == BankFormat.BAI2
                ? Bai2Writer.write(statement, Bai2Options.DEFAULT)
                : BankCsvWriter.write(statement);
        return new GeneratedBankStatement(
                fileName(request.accountRef(), request.asOfDate(), request.format(), groupStatus),
                request.format(),
                content);
    }
}
