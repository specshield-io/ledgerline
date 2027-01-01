package com.specshield.ledgerline.persistence;

import com.specshield.ledgerline.application.SettlementStore;
import com.specshield.ledgerline.domain.Money;
import com.specshield.ledgerline.domain.OrderIds;
import com.specshield.ledgerline.domain.recon.PayoutStatus;
import com.specshield.ledgerline.domain.recon.ReportingCategory;
import com.specshield.ledgerline.domain.recon.SettlementBalanceSummary;
import com.specshield.ledgerline.domain.recon.SettlementFile;
import com.specshield.ledgerline.domain.recon.SettlementLine;
import com.specshield.ledgerline.domain.recon.SettlementPayout;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The settlement source tables of V8 with plain SQL. Rows are inserted, never updated. */
@Repository
public class JdbcSettlementStore implements SettlementStore {

    private static final String LINE_SELECT = """
            SELECT l.id, l.line_no, l.balance_transaction_id, l.payout_id, p.effective_at, l.reporting_category,
                l.payment_id, l.order_id, l.gross_minor, l.fee_minor, l.net_minor, l.created_at, l.available_on,
                l.description, CASE WHEN l.reporting_category = 'payout' THEN p.trace_id END AS trace_id,
                l.related_payout_id
            FROM settlement_lines l
            LEFT JOIN settlement_payouts p ON p.payout_id = l.payout_id""";

    private static final String PAYOUT_COLUMNS = """
            payout_id, effective_at, expected_arrival_date, amount_minor, status, trace_id, reference_token,
            descriptor""";

    private final JdbcClient jdbc;
    private final OrderIds ids;

    JdbcSettlementStore(JdbcClient jdbc, OrderIds ids) {
        this.jdbc = jdbc;
        this.ids = ids;
    }

    @Override
    public Optional<StoredSettlementFile> findFile(UUID fileId) {
        return jdbc.sql("""
                        SELECT id, processor_account_id, business_date, received_at, ending_balance_minor
                        FROM settlement_files WHERE id = :id
                        """)
                .param("id", fileId)
                .query((rs, n) -> new StoredSettlementFile(
                        rs.getObject("id", UUID.class),
                        rs.getString("processor_account_id"),
                        rs.getObject("business_date", LocalDate.class),
                        rs.getTimestamp("received_at").toInstant(),
                        rs.getLong("ending_balance_minor")))
                .optional();
    }

    @Override
    public Optional<UUID> findFileIdBySha(String sha256) {
        return jdbc.sql("SELECT id FROM settlement_files WHERE raw_sha256 = :sha")
                .param("sha", sha256)
                .query(UUID.class)
                .optional();
    }

    @Override
    public UUID insertFile(
            SettlementFile parsed,
            List<SettlementPayout> payouts,
            String itemizedRaw,
            String balanceRaw,
            String sha256,
            Instant receivedAt) {
        UUID id = ids.next();
        jdbc.sql("""
                        INSERT INTO settlement_files (id, processor_account_id, business_date, file_name, row_count,
                            starting_balance_minor, activity_minor, payouts_minor, ending_balance_minor, raw_sha256,
                            raw_content, balance_content, received_at)
                        VALUES (:id, :account, :businessDate, :fileName, :rows, :starting, :activity, :payouts,
                            :ending, :sha, :raw, :balance, :receivedAt)
                        """)
                .param("id", id)
                .param("account", parsed.processorAccountId())
                .param("businessDate", parsed.businessDate())
                .param("fileName", parsed.fileName())
                .param("rows", parsed.lines().size())
                .param("starting", parsed.summary().startingMinor())
                .param("activity", parsed.summary().activityMinor())
                .param("payouts", parsed.summary().payoutsMinor())
                .param("ending", parsed.summary().endingMinor())
                .param("sha", sha256)
                .param("raw", itemizedRaw)
                .param("balance", balanceRaw)
                .param("receivedAt", Timestamp.from(receivedAt))
                .update();
        for (SettlementLine l : parsed.lines()) {
            jdbc.sql("""
                            INSERT INTO settlement_lines (file_id, line_no, balance_transaction_id, payout_id,
                                related_payout_id, reporting_category, payment_id, order_id, currency, gross_minor,
                                fee_minor, net_minor, created_at, available_on, description)
                            VALUES (:fileId, :lineNo, :txn, :payoutId, :related, :category, :paymentId, :orderId,
                                :currency, :gross, :fee, :net, :createdAt, :availableOn, :description)
                            """)
                    .param("fileId", id)
                    .param("lineNo", l.lineNo())
                    .param("txn", l.balanceTransactionId())
                    .param("payoutId", l.payoutId())
                    .param("related", l.relatedPayoutId())
                    .param("category", l.category().wire())
                    .param("paymentId", l.paymentId())
                    .param("orderId", l.orderId())
                    .param("currency", Money.USD)
                    .param("gross", l.grossMinor())
                    .param("fee", l.feeMinor())
                    .param("net", l.netMinor())
                    .param("createdAt", Timestamp.from(l.createdAt()))
                    .param("availableOn", l.availableOn())
                    .param("description", l.description())
                    .update();
        }
        for (SettlementPayout p : payouts) {
            jdbc.sql("""
                            INSERT INTO settlement_payouts (payout_id, file_id, processor_account_id, effective_at,
                                expected_arrival_date, amount_minor, status, trace_id, reference_token, descriptor)
                            VALUES (:payoutId, :fileId, :account, :effectiveAt, :expected, :amount, :status, :traceId,
                                :token, :descriptor)
                            ON CONFLICT (payout_id) DO NOTHING
                            """)
                    .param("payoutId", p.payoutId())
                    .param("fileId", id)
                    .param("account", parsed.processorAccountId())
                    .param("effectiveAt", Timestamp.from(p.effectiveAt()))
                    .param("expected", p.expectedArrivalDate())
                    .param("amount", p.amountMinor())
                    .param("status", p.status().name())
                    .param("traceId", p.traceId())
                    .param("token", p.referenceToken())
                    .param("descriptor", p.descriptor())
                    .update();
        }
        return id;
    }

    @Override
    public Optional<FileHeader> fileHeader(UUID fileId) {
        return jdbc.sql("""
                        SELECT file_name, raw_sha256, received_at, starting_balance_minor, activity_minor,
                            payouts_minor, ending_balance_minor
                        FROM settlement_files WHERE id = :id
                        """)
                .param("id", fileId)
                .query((rs, n) -> new FileHeader(
                        rs.getString("file_name"),
                        rs.getString("raw_sha256"),
                        rs.getTimestamp("received_at").toInstant(),
                        new SettlementBalanceSummary(
                                rs.getLong("starting_balance_minor"),
                                rs.getLong("activity_minor"),
                                rs.getLong("payouts_minor"),
                                rs.getLong("ending_balance_minor"))))
                .optional();
    }

    @Override
    public Optional<RawFile> rawFile(UUID fileId) {
        return jdbc.sql("SELECT file_name, raw_content FROM settlement_files WHERE id = :id")
                .param("id", fileId)
                .query((rs, n) -> new RawFile(rs.getString("file_name"), rs.getString("raw_content")))
                .optional();
    }

    @Override
    public Optional<SettlementLine> findLine(long lineId) {
        return jdbc.sql(LINE_SELECT + " WHERE l.id = :id")
                .param("id", lineId)
                .query(JdbcSettlementStore::mapLine)
                .optional();
    }

    /** The payout's effective time and, on its payout row, its trace id come from settlement_payouts. */
    @Override
    public List<SettlementLine> linesForFile(UUID fileId) {
        return jdbc.sql("""
                        SELECT l.id, l.line_no, l.balance_transaction_id, l.payout_id, p.effective_at,
                            l.reporting_category, l.payment_id, l.order_id, l.gross_minor, l.fee_minor, l.net_minor,
                            l.created_at, l.available_on, l.description,
                            CASE WHEN l.reporting_category = 'payout' THEN p.trace_id END AS trace_id,
                            l.related_payout_id
                        FROM settlement_lines l
                        LEFT JOIN settlement_payouts p ON p.payout_id = l.payout_id
                        WHERE l.file_id = :fileId
                        ORDER BY l.line_no
                        """)
                .param("fileId", fileId)
                .query(JdbcSettlementStore::mapLine)
                .list();
    }

    @Override
    public List<SettlementPayout> payoutsForAccount(String processorAccountId) {
        return jdbc.sql("SELECT " + PAYOUT_COLUMNS
                        + " FROM settlement_payouts WHERE processor_account_id = :account"
                        + " ORDER BY effective_at, payout_id")
                .param("account", processorAccountId)
                .query(JdbcSettlementStore::mapPayout)
                .list();
    }

    @Override
    public Optional<SettlementPayout> findPayoutByReferenceToken(String referenceToken) {
        return jdbc.sql("SELECT " + PAYOUT_COLUMNS
                        + " FROM settlement_payouts WHERE reference_token = :token ORDER BY effective_at DESC LIMIT 1")
                .param("token", referenceToken)
                .query(JdbcSettlementStore::mapPayout)
                .optional();
    }

    @Override
    public Optional<Long> latestEndingBalance(String processorAccountId) {
        return jdbc.sql("""
                        SELECT ending_balance_minor FROM settlement_files WHERE processor_account_id = :account
                        ORDER BY business_date DESC, received_at DESC, id DESC LIMIT 1
                        """)
                .param("account", processorAccountId)
                .query(Long.class)
                .optional();
    }

    @Override
    public long unmatchedPaidPayoutsMinor(String processorAccountId) {
        return jdbc.sql("""
                        SELECT COALESCE(SUM(p.amount_minor), 0) FROM settlement_payouts p
                        WHERE p.processor_account_id = :account AND p.status = 'PAID'
                          AND NOT EXISTS (SELECT 1 FROM journal_entries e
                                          WHERE e.entry_type = 'BANK_DEPOSIT' AND e.payout_id = p.payout_id)
                        """)
                .param("account", processorAccountId)
                .query(Long.class)
                .single();
    }

    private static SettlementLine mapLine(ResultSet rs, int rowNum) throws SQLException {
        Timestamp effective = rs.getTimestamp("effective_at");
        return new SettlementLine(
                rs.getLong("id"),
                rs.getInt("line_no"),
                rs.getString("balance_transaction_id"),
                rs.getString("payout_id"),
                effective == null ? null : effective.toInstant(),
                ReportingCategory.fromWire(rs.getString("reporting_category")),
                rs.getString("payment_id"),
                rs.getObject("order_id", UUID.class),
                rs.getLong("gross_minor"),
                rs.getLong("fee_minor"),
                rs.getLong("net_minor"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getObject("available_on", LocalDate.class),
                rs.getString("description"),
                rs.getString("trace_id"),
                rs.getString("related_payout_id"));
    }

    private static SettlementPayout mapPayout(ResultSet rs, int rowNum) throws SQLException {
        return new SettlementPayout(
                rs.getString("payout_id"),
                rs.getTimestamp("effective_at").toInstant(),
                rs.getObject("expected_arrival_date", LocalDate.class),
                rs.getLong("amount_minor"),
                PayoutStatus.valueOf(rs.getString("status")),
                rs.getString("trace_id"),
                rs.getString("reference_token"),
                rs.getString("descriptor"));
    }
}
