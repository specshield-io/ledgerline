package com.specshield.ledgerline.persistence;

import com.specshield.ledgerline.application.JournalStore;
import com.specshield.ledgerline.application.LedgerQueries;
import com.specshield.ledgerline.domain.Money;
import com.specshield.ledgerline.domain.ledger.AccountCode;
import com.specshield.ledgerline.domain.ledger.EntryType;
import com.specshield.ledgerline.domain.ledger.JournalEntry;
import com.specshield.ledgerline.domain.ledger.JournalLine;
import com.specshield.ledgerline.domain.ledger.Side;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The journal tables with plain SQL. Writes join the caller's transaction (JpaTransactionManager shares the
 * connection), so an entry commits atomically with the order change; the deferred trigger journal_lines_balanced
 * checks the balance at that commit.
 */
@Repository
public class JdbcJournalStore implements JournalStore, LedgerQueries {

    private static final String ENTRY_COLUMNS = """
            e.id, e.entry_type, e.source_type, e.source_id, e.processor_account_id, e.order_id, e.payment_id,
            e.payout_id, e.reverses_entry_id, e.description, e.effective_at""";

    /** Unreversed entries: no REVERSAL points at them. */
    private static final String NOT_REVERSED =
            "NOT EXISTS (SELECT 1 FROM journal_entries r WHERE r.reverses_entry_id = e.id)";

    private final JdbcClient jdbc;

    JdbcJournalStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insertIfAbsent(JournalEntry entry, String createdBy, Instant createdAt) {
        Optional<UUID> inserted = jdbc.sql("""
                        INSERT INTO journal_entries (id, entry_type, source_type, source_id, processor_account_id,
                            order_id, payment_id, payout_id, reverses_entry_id, description, effective_at, created_at,
                            created_by)
                        VALUES (:id, :entryType, :sourceType, :sourceId, :account, :orderId, :paymentId, :payoutId,
                            :reverses, :description, :effectiveAt, :createdAt, :createdBy)
                        ON CONFLICT ON CONSTRAINT journal_entries_source_unique DO NOTHING
                        RETURNING id
                        """)
                .param("id", entry.id())
                .param("entryType", entry.type().name())
                .param("sourceType", entry.sourceType())
                .param("sourceId", entry.sourceId())
                .param("account", entry.processorAccountId())
                .param("orderId", entry.orderId())
                .param("paymentId", entry.paymentId())
                .param("payoutId", entry.payoutId())
                .param("reverses", entry.reversesEntryId())
                .param("description", entry.description())
                .param("effectiveAt", Timestamp.from(entry.effectiveAt()))
                .param("createdAt", Timestamp.from(createdAt))
                .param("createdBy", createdBy)
                .query(UUID.class)
                .optional();
        if (inserted.isEmpty()) {
            return false;
        }
        insertLines(entry);
        return true;
    }

    /** All lines in one multi-row INSERT, numbered 1..n in the entry's order. */
    private void insertLines(JournalEntry entry) {
        StringBuilder sql = new StringBuilder(
                "INSERT INTO journal_lines (entry_id, line_no, account_code, side, amount_minor, currency) VALUES ");
        List<JournalLine> lines = entry.lines();
        for (int i = 0; i < lines.size(); i++) {
            sql.append(i == 0 ? "" : ", ")
                    .append("(:entryId, :lineNo")
                    .append(i)
                    .append(", :account")
                    .append(i)
                    .append(", :side")
                    .append(i)
                    .append(", :amount")
                    .append(i)
                    .append(", :currency")
                    .append(i)
                    .append(")");
        }
        JdbcClient.StatementSpec statement = jdbc.sql(sql.toString()).param("entryId", entry.id());
        for (int i = 0; i < lines.size(); i++) {
            JournalLine line = lines.get(i);
            statement = statement
                    .param("lineNo" + i, (short) (i + 1))
                    .param("account" + i, line.account().code())
                    .param("side" + i, line.side().code())
                    .param("amount" + i, line.amount().amountMinor())
                    .param("currency" + i, line.amount().currency());
        }
        statement.update();
    }

    @Override
    public Optional<JournalEntry> findBySource(String sourceType, String sourceId) {
        return find("e.source_type = :a AND e.source_id = :b", Map.of("a", sourceType, "b", sourceId)).stream()
                .findFirst();
    }

    @Override
    public Optional<JournalEntry> findById(UUID entryId) {
        return find("e.id = :a", Map.of("a", entryId)).stream().findFirst();
    }

    @Override
    public List<JournalEntry> findByOrderId(UUID orderId) {
        return find("e.order_id = :a", Map.of("a", orderId));
    }

    @Override
    public List<JournalEntry> findByPaymentId(String paymentId) {
        return find("e.payment_id = :a", Map.of("a", paymentId));
    }

    @Override
    public boolean existsByPayout(String payoutId, EntryType type) {
        return jdbc.sql(
                        "SELECT EXISTS (SELECT 1 FROM journal_entries WHERE payout_id = :payoutId AND entry_type = :type)")
                .param("payoutId", payoutId)
                .param("type", type.name())
                .query(Boolean.class)
                .single();
    }

    @Override
    public List<JournalEntry> findByProcessorAccount(String processorAccountId) {
        return find("e.processor_account_id = :a", Map.of("a", processorAccountId));
    }

    /** Entries matching {@code where}, oldest first, each with its lines in line_no order. */
    private List<JournalEntry> find(String where, Map<String, Object> params) {
        List<EntryRow> entries = jdbc.sql("SELECT " + ENTRY_COLUMNS + " FROM journal_entries e WHERE " + where
                        + " ORDER BY e.effective_at, e.created_at, e.id")
                .params(params)
                .query(JdbcJournalStore::mapEntry)
                .list();
        if (entries.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<JournalLine>> lines = new LinkedHashMap<>();
        jdbc.sql("""
                        SELECT l.entry_id, l.account_code, l.side, l.amount_minor, l.currency
                          FROM journal_lines l JOIN journal_entries e ON e.id = l.entry_id
                         WHERE\s""" + where + " ORDER BY l.entry_id, l.line_no")
                .params(params)
                .query((rs, n) -> {
                    lines.computeIfAbsent(rs.getObject("entry_id", UUID.class), k -> new ArrayList<>())
                            .add(new JournalLine(
                                    AccountCode.fromCode(rs.getString("account_code")),
                                    Side.fromCode(rs.getString("side")),
                                    new Money(rs.getLong("amount_minor"), rs.getString("currency"))));
                    return n;
                })
                .list();
        return entries.stream()
                .map(e -> e.toEntry(lines.getOrDefault(e.id(), List.of())))
                .toList();
    }

    // ---- LedgerQueries: read-only, one statement each ----------------------------------------------------------

    @Override
    public List<UUID> unbalancedEntryIds() {
        return jdbc.sql("""
                        SELECT e.id FROM journal_entries e LEFT JOIN journal_lines l ON l.entry_id = e.id
                         GROUP BY e.id
                        HAVING count(l.id) < 2
                            OR coalesce(sum(l.amount_minor) FILTER (WHERE l.side = 'D'), 0)
                               <> coalesce(sum(l.amount_minor) FILTER (WHERE l.side = 'C'), 0)
                         ORDER BY e.id
                        """).query(UUID.class).list();
    }

    @Override
    public List<UUID> entriesWithBadLines() {
        return jdbc.sql("""
                        SELECT DISTINCT entry_id FROM journal_lines
                         WHERE amount_minor <= 0 OR currency <> 'USD'
                         ORDER BY entry_id
                        """).query(UUID.class).list();
    }

    @Override
    public boolean appendOnlyTriggersPresent() {
        // tgenabled 'D' means disabled (ALTER TABLE ... DISABLE TRIGGER).
        return jdbc.sql("""
                        SELECT count(DISTINCT tgname) = 3 FROM pg_trigger
                         WHERE tgname IN ('journal_entries_append_only', 'journal_lines_append_only',
                                          'journal_lines_balanced')
                           AND tgenabled <> 'D'
                        """).query(Boolean.class).single();
    }

    @Override
    public long[] totalDebitsCredits() {
        return jdbc.sql("""
                        SELECT coalesce(sum(amount_minor) FILTER (WHERE side = 'D'), 0) AS debits,
                               coalesce(sum(amount_minor) FILTER (WHERE side = 'C'), 0) AS credits
                          FROM journal_lines
                        """)
                .query((rs, n) -> new long[] {rs.getLong("debits"), rs.getLong("credits")})
                .single();
    }

    @Override
    public List<UUID> paidOrdersWithoutSingleCapture() {
        return jdbc.sql("""
                        WITH captures AS (
                            SELECT e.order_id,
                                   count(DISTINCT e.id) AS n,
                                   coalesce(sum(l.amount_minor)
                                       FILTER (WHERE l.account_code = '4000' AND l.side = 'C'), 0) AS revenue
                              FROM journal_entries e JOIN journal_lines l ON l.entry_id = e.id
                             WHERE e.entry_type = 'CAPTURE' AND e.order_id IS NOT NULL AND\s""" + NOT_REVERSED + """

                             GROUP BY e.order_id)
                        SELECT o.id FROM orders o LEFT JOIN captures c ON c.order_id = o.id
                         WHERE o.status IN ('PAID', 'PARTIALLY_REFUNDED', 'REFUNDED')
                           AND (coalesce(c.n, 0) <> 1 OR coalesce(c.revenue, 0) <> o.amount_minor)
                         ORDER BY o.id
                        """).query(UUID.class).list();
    }

    @Override
    public List<UUID> ordersRefundedBeyondCapture() {
        return jdbc.sql("""
                        SELECT e.order_id FROM journal_entries e JOIN journal_lines l ON l.entry_id = e.id
                         WHERE e.order_id IS NOT NULL AND e.entry_type IN ('CAPTURE', 'REFUND') AND\s""" + NOT_REVERSED + """

                         GROUP BY e.order_id
                        HAVING coalesce(sum(l.amount_minor)
                                   FILTER (WHERE e.entry_type = 'REFUND' AND l.account_code = '4900' AND l.side = 'D'), 0)
                             > coalesce(sum(l.amount_minor)
                                   FILTER (WHERE e.entry_type = 'CAPTURE' AND l.account_code = '4000' AND l.side = 'C'), 0)
                         ORDER BY e.order_id
                        """).query(UUID.class).list();
    }

    @Override
    public Map<String, Long> accountBalances(String processorAccountId) {
        Map<String, Long> balances = new TreeMap<>();
        jdbc.sql("""
                        SELECT l.account_code,
                               sum(CASE l.side WHEN 'D' THEN l.amount_minor ELSE -l.amount_minor END) AS balance
                          FROM journal_lines l JOIN journal_entries e ON e.id = l.entry_id
                         WHERE e.processor_account_id = :account
                         GROUP BY l.account_code
                        """)
                .param("account", processorAccountId)
                .query((rs, n) -> balances.put(rs.getString("account_code"), rs.getLong("balance")))
                .list();
        return balances;
    }

    @Override
    public List<TrialBalanceRow> trialBalance(String processorAccountId) {
        return jdbc.sql("""
                        SELECT a.code, a.name, a.account_type, a.normal_side,
                               coalesce(sum(l.amount_minor) FILTER (WHERE l.side = 'D'), 0) AS debits,
                               coalesce(sum(l.amount_minor) FILTER (WHERE l.side = 'C'), 0) AS credits
                          FROM ledger_accounts a
                          LEFT JOIN (journal_lines l JOIN journal_entries e
                                         ON e.id = l.entry_id AND e.processor_account_id = :account)
                                 ON l.account_code = a.code
                         GROUP BY a.code, a.name, a.account_type, a.normal_side
                         ORDER BY a.code
                        """)
                .param("account", processorAccountId)
                .query((rs, n) -> {
                    long debits = rs.getLong("debits");
                    long credits = rs.getLong("credits");
                    return new TrialBalanceRow(
                            rs.getString("code"),
                            rs.getString("name"),
                            rs.getString("account_type"),
                            rs.getString("normal_side"),
                            debits,
                            credits,
                            Math.subtractExact(debits, credits));
                })
                .list();
    }

    @Override
    public List<JournalEntry> entries(UUID orderId, String paymentId, String processorAccountId, int limit) {
        Map<UUID, EntryRow> rows = new LinkedHashMap<>();
        Map<UUID, List<JournalLine>> lines = new LinkedHashMap<>();
        jdbc.sql("WITH page AS (SELECT " + ENTRY_COLUMNS + """
                         FROM journal_entries e
                        WHERE (CAST(:orderId AS uuid) IS NULL OR e.order_id = CAST(:orderId AS uuid))
                          AND (CAST(:paymentId AS varchar) IS NULL OR e.payment_id = CAST(:paymentId AS varchar))
                          AND (CAST(:account AS varchar) IS NULL OR e.processor_account_id = CAST(:account AS varchar))
                        ORDER BY e.effective_at DESC, e.id DESC
                        LIMIT :limit)
                        SELECT page.*, l.account_code, l.side, l.amount_minor, l.currency
                          FROM page JOIN journal_lines l ON l.entry_id = page.id
                         ORDER BY page.effective_at DESC, page.id DESC, l.line_no
                        """)
                .param("orderId", orderId)
                .param("paymentId", paymentId)
                .param("account", processorAccountId)
                .param("limit", limit)
                .query((rs, n) -> {
                    EntryRow row = mapEntry(rs, n);
                    rows.putIfAbsent(row.id(), row);
                    lines.computeIfAbsent(row.id(), k -> new ArrayList<>())
                            .add(new JournalLine(
                                    AccountCode.fromCode(rs.getString("account_code")),
                                    Side.fromCode(rs.getString("side")),
                                    new Money(rs.getLong("amount_minor"), rs.getString("currency"))));
                    return n;
                })
                .list();
        return rows.values().stream().map(r -> r.toEntry(lines.get(r.id()))).toList();
    }

    private record EntryRow(
            UUID id,
            EntryType type,
            String sourceType,
            String sourceId,
            String processorAccountId,
            UUID orderId,
            String paymentId,
            String payoutId,
            UUID reversesEntryId,
            String description,
            Instant effectiveAt) {

        JournalEntry toEntry(List<JournalLine> lines) {
            return new JournalEntry(
                    id,
                    type,
                    sourceType,
                    sourceId,
                    processorAccountId,
                    orderId,
                    paymentId,
                    payoutId,
                    reversesEntryId,
                    description,
                    effectiveAt,
                    lines);
        }
    }

    private static EntryRow mapEntry(ResultSet rs, int rowNum) throws SQLException {
        return new EntryRow(
                rs.getObject("id", UUID.class),
                EntryType.valueOf(rs.getString("entry_type")),
                rs.getString("source_type"),
                rs.getString("source_id"),
                rs.getString("processor_account_id"),
                rs.getObject("order_id", UUID.class),
                rs.getString("payment_id"),
                rs.getString("payout_id"),
                rs.getObject("reverses_entry_id", UUID.class),
                rs.getString("description"),
                rs.getTimestamp("effective_at").toInstant());
    }
}
