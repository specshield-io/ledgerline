package com.specshield.ledgerline;

import com.specshield.ledgerline.application.BankStatementSource.BankActivity;
import com.specshield.ledgerline.application.BankStatementSource.BankStatementRequest;
import com.specshield.ledgerline.application.ProcessorSettlementSource.PayoutPlan;
import com.specshield.ledgerline.application.ProcessorSettlementSource.ProcessorActivity;
import com.specshield.ledgerline.application.ProcessorSettlementSource.SettlementRequest;
import com.specshield.ledgerline.application.ReconProperties;
import com.specshield.ledgerline.domain.recon.BankFormat;
import com.specshield.ledgerline.domain.recon.BusinessCalendar;
import com.specshield.ledgerline.domain.recon.ReportingCategory;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The synthetic recon example of ADR 0007 as generator requests: 3 charges and 1 refund settled by one payout of 168.43,
 * and the SYNTHETIC BANK statement that credits it. Matches the committed fixtures under src/test/resources/recon.
 */
public final class ReconSamples {

    public static final String ACCOUNT = "mp_acct_7f3a9c21";
    public static final LocalDate DAY = LocalDate.parse("2026-12-24");
    public static final String PAYOUT_ID = "po_7f3a9c21d0e4b8a1c2d3e4f5";
    public static final Instant PAYOUT_AT = Instant.parse("2026-12-24T00:00:00Z");
    public static final String TRACE_ID = "000000010000001";
    public static final String BANK_ACCOUNT = "000123456789";
    public static final long PAYOUT_MINOR = 16843;
    public static final long OPENING_MINOR = 1_500_000;

    private ReconSamples() {}

    /** The defaults of application.yml. */
    public static ReconProperties properties() {
        return new ReconProperties(
                false,
                DAY,
                LocalTime.of(22, 0),
                LocalTime.of(21, 0),
                2,
                List.of(LocalDate.parse("2026-12-25"), LocalDate.parse("2027-01-01")),
                BankFormat.BAI2,
                100_000,
                1_000_000,
                2,
                1500,
                OPENING_MINOR,
                BANK_ACCOUNT);
    }

    public static BusinessCalendar calendar() {
        return new BusinessCalendar(Set.copyOf(properties().holidays()));
    }

    public static String resource(String path) {
        try (InputStream in = ReconSamples.class.getResourceAsStream("/recon/" + path)) {
            if (in == null) {
                throw new IllegalStateException("missing fixture " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String n(int i) {
        return "7f3a9c21000000000000000" + i;
    }

    public static ProcessorActivity activity(
            int i, ReportingCategory category, int order, String created, long gross, long fee, String payoutId) {
        return new ProcessorActivity(
                "txn_" + n(i),
                category,
                "mp_" + n(order),
                UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-7f3a9c21000" + order),
                gross,
                fee,
                Instant.parse(created),
                payoutId,
                null,
                category == ReportingCategory.REFUND ? "Refund for Ledgerline demo order" : "Ledgerline demo order");
    }

    public static List<ProcessorActivity> exampleActivity() {
        return List.of(
                activity(1, ReportingCategory.CHARGE, 1, "2026-12-23T14:05:00Z", 4999, 175, PAYOUT_ID),
                activity(2, ReportingCategory.CHARGE, 2, "2026-12-23T16:40:00Z", 2500, 103, PAYOUT_ID),
                activity(3, ReportingCategory.CHARGE, 3, "2026-12-23T19:12:00Z", 12000, 378, PAYOUT_ID),
                activity(4, ReportingCategory.REFUND, 1, "2026-12-23T21:30:00Z", -2000, 0, PAYOUT_ID));
    }

    public static PayoutPlan examplePayout() {
        return new PayoutPlan(PAYOUT_ID, PAYOUT_AT, TRACE_ID, null);
    }

    /** 3 charges and 1 refund, all settled by {@link #PAYOUT_ID}; starting balance 0. */
    public static SettlementRequest exampleSettlement(String processorAccountId) {
        return new SettlementRequest(processorAccountId, DAY, 0, exampleActivity(), List.of(examplePayout()), Set.of());
    }

    /**
     * The bank statement of the committed fixtures: the payout deposit (with a trace continuation when {@code trace}),
     * a customer ACH credit and a service fee.
     */
    public static BankStatementRequest exampleStatement(
            String processorAccountId, BankFormat format, Integer groupStatus, boolean trace) {
        return new BankStatementRequest(
                processorAccountId,
                BANK_ACCOUNT,
                DAY,
                format,
                OPENING_MINOR,
                groupStatus,
                List.of(
                        new BankActivity(
                                "165",
                                218437,
                                DAY,
                                "P0000001",
                                "PO-7F3A9C21",
                                "MOCKPAY TRANSFER PO-7F3A9C21 LEDGERLINE DEMO",
                                trace ? List.of("TRACE " + TRACE_ID) : List.of()),
                        new BankActivity(
                                "142", 25000, DAY, "A0000002", null, "ACH CREDIT SYNTHETIC CUSTOMER CO", List.of()),
                        new BankActivity("698", 3500, DAY, "S0000003", null, "MONTHLY SERVICE FEE", List.of())));
    }
}
